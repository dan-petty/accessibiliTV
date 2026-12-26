package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.ActiveProtection
import com.danielpetty.accessibilitv.core.settings.Strength
import kotlin.math.abs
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
        val choices = listOf("nothing", "in the menu", "in the loud programme", "up", "down", "down because it comes back", "up and down again", "up, and down for something loud", "up, but in another app", "up before another app", "before another app can be heard")
        for (speech in listOf(false, true)) for (chosen in choices) {
            val sofa = Sofa(speech = speech)
            sofa.hear(400.0, speechDb + 12)
            // Sometimes Android does not know how much that is.
            if (chosen == "in the loud programme") for (byDb in listOf(8.0, Double.NaN, Double.POSITIVE_INFINITY, -4.0)) sofa.press(byDb)
            var before = sofa.hear(3.0, speechDb)
            assertTrue(before < -5, "$chosen, $before dB at first")
            when (chosen) {
                "in the menu" -> sofa.press(8.0, isPlaying = false)
                "up" -> repeat(4) { sofa.press(2.0) }
                "down" -> sofa.press(-4.0)
                "down because it comes back" -> {
                    before = sofa.hear(45.0, speechDb)
                    sofa.press(-4.0)
                }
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
            when (chosen) {
                "up" -> assertEquals(before + 8, after, 1.0, name)
                "down because it comes back" -> assertEquals(before - 4, after, 1.0, name)
                // They have meant the loud programme.
                "down" -> assertEquals(-4.0, after, 2.1, name)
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

    /** If somebody had to do that again after each of them, the volume would climb all evening. */
    @Test
    fun `after each loud scene, quiet voices are soon as loud again as somebody has set them by ear`() {
        for (meterAfterEffect in listOf(false, true)) for (voicesDb in listOf(-4.0, -8.0, -12.0)) {
            val sofa = Sofa(meterAfterEffect)
            sofa.hear(60.0, speechDb + voicesDb)
            sofa.hear(60.0, speechDb + 10)
            sofa.hear(4.0, speechDb + voicesDb)
            while (sofa.now(speechDb + voicesDb) < -1) {
                sofa.press(2.0)
                sofa.hear(0.5, speechDb + voicesDb)
            }
            val chosen = sofa.hear(4.0, speechDb + voicesDb)
            repeat(5) {
                sofa.hear(60.0, speechDb + 10)
                assertEquals(chosen, sofa.hear(4.0, speechDb + voicesDb), 1.0, "voices at $voicesDb dB after loud scene ${it + 1}, meter behind the effect: $meterAfterEffect")
            }
        }
    }

    /** Lifting them is what somebody has asked for, and it has nothing to do with what was turned down for something loud. */
    @Test
    fun `a key in a quiet moment does not keep quiet voices from being lifted`() {
        for (loudDb in listOf(0, 12)) for (byDb in listOf(-2.0, 2.0, 8.0, 14.0)) {
            val sofa = Sofa(speech = true, liftDb = 6.0)
            sofa.hear(400.0, speechDb + loudDb)
            val turnedDownDb = -8 - sofa.hear(4.0, speechDb - 8)
            sofa.press(byDb)
            // What makes up for that is held.
            val louderDb = if (byDb < 0) byDb else maxOf(0.0, byDb - turnedDownDb)
            assertEquals(-8 + 6 + louderDb, sofa.hear(60.0, speechDb - 8), 1.0, "by $byDb dB after sound at $loudDb dB")
        }
    }

    @Test
    fun `whoever turns the TV up and straight back down finds everything as it was before`() {
        for (mostHeldDb in listOf(0.0, 4.0, 12.0)) for ((filmS, loudS) in listOf(0.0 to 20.0, 0.0 to 400.0, 400.0 to 20.0)) for (voicesDb in listOf(0.0, -8.0)) for (up in 1..7) {
            val name = "$up steps up, voices at $voicesDb dB after $loudS loud seconds and $filmS s of a quiet film before that, at most $mostHeldDb dB held"
            val (pressed, not) = List(2) { Sofa(mostHeldDb = mostHeldDb) }
            fun assertSame(seconds: Double, rmsDb: Double, app: String = "TV") {
                // Whoever turns the TV up says that the voices are quiet. So for a few minutes, the limits are lower.
                assertEquals(not.hear(seconds, rmsDb, app), pressed.hear(seconds, rmsDb, app), 2.1, name)
                assertTrue(pressed.now(speechDb + 22) < not.now(speechDb + 22) + 0.5, "$name: a scream")
                assertEquals(not.gainDb, pressed.gainDb, 1.0, name)
            }
            if (filmS > 0) assertSame(filmS, speechDb - 8)
            assertSame(loudS, speechDb + 12)
            assertSame(5.0, speechDb + voicesDb)
            // They may have turned it down before that, because it was coming back.
            if (up == 5) for (sofa in listOf(pressed, not)) {
                sofa.hear(40.0, speechDb + voicesDb)
                sofa.press(-2.0)
                sofa.hear(11.0, speechDb + voicesDb)
            }
            for (byDb in listOf(2.0, -2.0)) repeat(up) {
                pressed.press(byDb)
                for (sofa in listOf(pressed, not)) sofa.hear(if (up == 3) 4.0 else 0.3, speechDb + voicesDb)
            }
            assertEquals(0.0, pressed.heldDb, 1e-9, name)
            assertSame(0.0, speechDb + voicesDb)
            assertSame(60.0, speechDb + voicesDb)
            assertSame(5.0, speechDb, app = "news")
            assertSame(300.0, speechDb)
        }
    }

    /** Normal voices show that it is not needed any more. */
    @Test
    fun `when the gain comes back by itself between two presses of a key, both count`() {
        for (waitS in listOf(0.6, 1.0, 3.0, 6.0)) {
            val sofa = Sofa()
            sofa.hear(20.0, speechDb + 12)
            sofa.hear(4.0, speechDb - 8)
            sofa.press(2.0)
            for (press in 2..3) {
                val before = sofa.hear(waitS, speechDb)
                sofa.press(2.0)
                assertTrue(sofa.now(speechDb) in before + 1.5..before + 3.5, "press $press after $waitS s: ${sofa.now(speechDb)} instead of $before dB")
            }
        }
    }

    @Test
    fun `whoever changes their mind once more hears each key press`() {
        for (mostHeldDb in listOf(0.0, 12.0)) for (laterDb in 6..13) {
            val sofa = Sofa(mostHeldDb = mostHeldDb)
            sofa.hear(400.0, speechDb + 12)
            sofa.hear(4.0, speechDb)
            sofa.press(2.0)
            sofa.press(-2.0)
            val before = sofa.hear(4.0, speechDb + laterDb)
            for (press in 1..4) {
                sofa.press(2.0)
                assertEquals(before + 2 * press, sofa.now(speechDb + laterDb), 1.5, "press $press in sound at $laterDb dB, at most $mostHeldDb dB held")
            }
        }
    }

    @Test
    fun `whoever turns the TV down just when something loud begins hears that in the voices after it as well`() {
        for (mostHeldDb in listOf(0.0, 12.0)) {
            val sofa = Sofa(mostHeldDb = mostHeldDb)
            sofa.hear(400.0, speechDb + 12)
            val voices = sofa.hear(4.0, speechDb)
            sofa.hear(0.5, speechDb + 22)
            sofa.press(-2.0)
            assertEquals(voices - 2, sofa.hear(4.0, speechDb), 1.0, "at most $mostHeldDb dB held")
        }
    }

    /** They mean the scream, and not the voices that they have turned up before. */
    @Test
    fun `whoever turns the TV down after something loud hears the next one quieter by as much, however short it was`() {
        for (voicesDb in listOf(0, -4, -8)) for (seconds in listOf(0.05, 0.1, 0.2, 0.3, 0.5, 1.0)) {
            val sofa = Sofa()
            sofa.hear(400.0, speechDb + 12)
            sofa.hear(4.0, speechDb + voicesDb)
            repeat(4) { sofa.press(2.0) }
            sofa.hear(1.0, speechDb + voicesDb)
            val loud = sofa.hear(seconds, speechDb + 22)
            sofa.hear(4.0, speechDb + voicesDb)
            repeat(2) { sofa.press(-2.0) }
            sofa.hear(1.0, speechDb + voicesDb)
            assertEquals(loud - 4, sofa.hear(seconds, speechDb + 22), 1.0, "$seconds s of it, voices at $voicesDb dB")
        }
    }

    @Test
    fun `when it turns out how loud everything is, a key has nothing to do with the ones before that`() {
        for (mostHeldDb in listOf(0.0, 12.0)) {
            fun sofa() = Sofa(mostHeldDb = mostHeldDb).apply {
                hear(400.0, speechDb + 12)
                hear(4.0, speechDb)
                press(2.0)
                isQuieterThanItSeemed(6.0)
            }
            // Now less has to be turned down, and that comes back at the same time.
            val pressed = sofa()
            val before = pressed.hear(0.1, speechDb - 6)
            pressed.press(2.0)
            assertTrue(pressed.now(speechDb - 6) in before + 1.5..before + 3.5, "${pressed.now(speechDb - 6)} instead of $before dB, at most $mostHeldDb dB held")
            val not = sofa()
            assertEquals(not.hear(5.0, speechDb - 14), not.hear(60.0, speechDb - 14), 0.5, "quiet voices stay as they are, at most $mostHeldDb dB held")
        }
    }

    /**
     * Behind the limiter, only the volume and what is held decide how loud that is. But whoever comes back up to an old number
     * hears it as before, also after a step too far.
     */
    @Test
    fun `whatever plays, no key makes something loud louder than by what the key does, or than it was with the same number before`() {
        for (seed in 0 until 300) {
            val random = Random(seed)
            val sofa = Sofa(mostHeldDb = listOf(0.0, 6.0, 12.0).random(random))
            val loudAt = mutableMapOf<Double, Double>()
            val justPassed = mutableSetOf<Double>()
            repeat(60) {
                val seconds = random.nextDouble(0.05, 15.0)
                sofa.hear(seconds, speechDb + random.nextDouble(-14.0, 14.0))
                if (seconds > 10) justPassed.clear()
                repeat(random.nextInt(4)) {
                    val before = sofa.volumeDb + sofa.heldDb
                    // They may have been there several times. What counts is when they have kept it there for a while.
                    loudAt.merge(sofa.volumeDb, before, ::maxOf)
                    val byDb = listOf(-4.0, -2.0, 2.0, 4.0).random(random)
                    sofa.press(byDb)
                    if (byDb > 0) justPassed += listOf(sofa.volumeDb, sofa.volumeDb - 2)
                    val loud = sofa.volumeDb + sofa.heldDb
                    val oldDb = loudAt[sofa.volumeDb]?.takeIf { byDb > 0 || sofa.volumeDb in justPassed }
                    val loudest = maxOf(before + maxOf(0.0, byDb), oldDb ?: before)
                    assertTrue(loud <= loudest + 1e-9, "seed $seed: from $before to $loud dB for a key of $byDb dB, before at this number: ${loudAt[sofa.volumeDb]}")
                }
            }
        }
    }

    /** They may have turned it down for a phone call or a loud scene, and have tried other numbers since. */
    @Test
    fun `whatever plays, whoever goes back up to a number that they know hears everything as if they had stayed there`() {
        val differences = (0 until 300).map { seed ->
            val random = Random(seed)
            val speech = random.nextBoolean()
            val (sofa, stayed) = List(2) { Sofa(speech = speech) }
            fun hear(seconds: Double) {
                // Not so loud that more gain could be missing than can be held.
                val rmsDb = speechDb + random.nextDouble(-14.0, 10.0)
                for (each in listOf(sofa, stayed)) each.hear(seconds, rmsDb)
            }
            // They may know other numbers as well.
            repeat(random.nextInt(8)) {
                hear(random.nextDouble(0.1, 30.0))
                val byDb = listOf(-4.0, -2.0, 2.0, 4.0).random(random)
                for (each in listOf(sofa, stayed)) each.press(byDb)
            }
            repeat(3) { hear(random.nextDouble(11.0, 40.0)) }
            fun press(byDb: Double) {
                sofa.press(byDb)
                assertTrue(sofa.volumeDb + sofa.heldDb <= stayed.volumeDb + stayed.heldDb + 1e-9, "seed $seed: at a lower number, something loud is louder than at the one that they know")
            }
            press(-8.0)
            repeat(random.nextInt(1, 10)) {
                hear(random.nextDouble(0.1, 30.0))
                val byDb = listOf(-4.0, -2.0, 2.0, 4.0).random(random)
                if (sofa.volumeDb + byDb < stayed.volumeDb) press(byDb)
            }
            while (sofa.volumeDb < stayed.volumeDb) {
                press(2.0)
                hear(0.3)
            }
            hear(2.0)
            assertEquals(stayed.heldDb, sofa.heldDb, 1e-9, "seed $seed")
            // The limits follow what was heard at the other numbers, and they decide what counts as a loud event.
            assertEquals(stayed.gainDb, sofa.gainDb, 3.0, "seed $seed")
            abs(stayed.gainDb - sofa.gainDb)
        }
        assertTrue(differences.count { it > 0.3 } < 30, "${differences.sortedDescending().take(30)}")
    }

    @Test
    fun `after a bang and a silence, the first words are as loud as always`() {
        val sofa = Sofa()
        val usual = sofa.hear(30.0, speechDb)
        val bang = sofa.hear(0.6, speechDb + 20)
        assertTrue(sofa.now(speechDb) < usual - 2, "the bang was turned down: $bang")
        sofa.hear(2.0, -90.0)
        assertEquals(usual, sofa.hear(0.05, speechDb), 0.1)
    }

    /** They know the number that the volume has when something else starts, even if they have only just set it. */
    @Test
    fun `whoever turns the TV down and back up right after something else has started has changed nothing`() {
        val (sofa, stayed) = List(2) { Sofa() }
        fun hear(seconds: Double, app: String = "something else") {
            for (each in listOf(sofa, stayed)) each.hear(seconds, speechDb + if (app == "TV") 12 else -8, app)
        }
        hear(60.0, "TV")
        for (each in listOf(sofa, stayed)) each.press(2.0)
        hear(3.0)
        sofa.press(-8.0)
        hear(20.0)
        sofa.press(8.0)
        hear(2.0)
        assertEquals(stayed.gainDb, sofa.gainDb, 0.1)
        assertEquals(stayed.heldDb, sofa.heldDb, 0.1)
    }

    @Test
    fun `voices that needed a while to come back do not need that again after the next loud scene`() {
        val sofa = Sofa(speech = true)
        sofa.hear(300.0, speechDb + 12)
        assertTrue(sofa.hear(4.0, speechDb) < -8, "far too quiet at first")
        val before = sofa.hear(60.0, speechDb)
        assertEquals(0.0, before, 2.5)
        sofa.hear(20.0, speechDb + 12)
        assertEquals(before, sofa.hear(4.0, speechDb), 1.5)
    }

    /** Whoever presses a key once or twice wants it that much louder, and not all that was turned down before. */
    @Test
    fun `quiet voices stay as loud as somebody has set them, and come back to that after each loud scene`() {
        for (mostHeldDb in listOf(0.0, 12.0)) for (loudS in listOf(20.0, 60.0)) for (steps in 1..4) {
            val name = "$steps steps up after $loudS loud seconds, at most $mostHeldDb dB held"
            val sofa = Sofa(mostHeldDb = mostHeldDb)
            sofa.hear(loudS, speechDb + 12)
            val before = sofa.hear(3.0, speechDb - 8)
            repeat(steps) {
                sofa.press(2.0)
                sofa.hear(0.3, speechDb - 8)
            }
            repeat(6) { assertEquals(before + 2 * steps, sofa.hear(10.0, speechDb - 8), 1.5, name) }
            // Where nothing can be held, they turn the TV back down for that.
            sofa.hear(loudS, speechDb + 12)
            if (mostHeldDb == 0.0) repeat(steps) { sofa.press(-2.0) }
            assertEquals(before + 2 * steps, sofa.hear(5.0, speechDb - 8), 1.5, "$name, after the next loud scene")
            // Normal voices show how much of it is not needed any more. But nothing gets louder than it would be without the guard.
            sofa.hear(5.0, speechDb)
            val after = sofa.hear(5.0, speechDb - 8)
            assertTrue(after in before + 2 * steps - 1.5..-7.5, "$name, after normal voices")
            sofa.hear(loudS, speechDb + 12)
            assertEquals(after, sofa.hear(5.0, speechDb - 8), 1.5, "$name, after normal voices and one more loud scene")
        }
    }

    /** That is only about how loud it is right now. Otherwise the voices of that app would be too quiet on all evenings to come. */
    @Test
    fun `turning the TV down does not keep an app turned down for good`() {
        val sofa = Sofa()
        sofa.hear(400.0, speechDb + 12)
        sofa.hear(4.0, speechDb - 4)
        sofa.press(-2.0)
        sofa.hear(5.0, speechDb, app = "news")
        assertEquals(-2.0, sofa.hear(300.0, speechDb), 2.1)
    }

    /** Whatever goes past the guard is louder by as much, until the volume is back. */
    @Test
    fun `no more than twelve decibels are held, and beyond that the volume makes up for the gain`() {
        val sofa = Sofa()
        val loud = sofa.hear(600.0, speechDb + 22)
        val voices = sofa.hear(4.0, speechDb)
        repeat(9) { sofa.press(2.0) }
        assertEquals(-12.0, sofa.heldDb, 0.1)
        assertEquals(voices + 18, sofa.hear(5.0, speechDb), 1.0)
        // What is loud is louder by up to the rest, until somebody turns the TV down for that.
        assertTrue(sofa.hear(60.0, speechDb + 22) in loud - 0.5..loud + 7)
        repeat(3) { sofa.press(-2.0) }
        assertTrue(sofa.hear(60.0, speechDb + 22) in loud - 6.5..loud + 1)
        assertEquals(voices + 18, sofa.hear(5.0, speechDb), 1.0, "that was about what is loud, and the voices stay as they were")
        assertEquals(loud, sofa.hear(60.0, speechDb + 22), 1.0)
    }

    /** To some soundbars, each new number is one key press. So the volume cannot go back there, and nothing can be held. */
    @Test
    fun `where nothing can be held, turning the TV up and back down once is enough`() {
        // After a short loud scene, voices that are as loud as usual come back by themselves.
        for ((voicesDb, loudS, waitS) in listOf(Triple(-8.0, 60.0, 0.0), Triple(-8.0, 400.0, 0.0), Triple(0.0, 400.0, 0.0), Triple(0.0, 400.0, 15.0))) {
            val sofa = Sofa(mostHeldDb = 0.0)
            val loud = sofa.hear(loudS, speechDb + 12)
            val voices = sofa.hear(5.0, speechDb + voicesDb)
            val steps = ((-1 - voices) / 2).toInt()
            repeat(steps) {
                sofa.press(2.0)
                if (it == 0) sofa.hear(waitS, speechDb + voicesDb)
            }
            val name = "voices at $voicesDb dB after $loudS loud seconds, $steps steps, $waitS s after the first one"
            assertTrue(steps > 0, name)
            val chosen = sofa.hear(5.0, speechDb + voicesDb)
            assertEquals(voices + 2 * steps, chosen, 1.0, name)
            // In a programme with quiet voices, loud sounds are held down further.
            val less = if (voicesDb < 0) 6.0 else 0.0
            assertTrue(sofa.hear(loudS, speechDb + 12) - loud - 2 * steps in -1.0 - less..1.0, name)
            repeat(steps) { sofa.press(-2.0) }
            repeat(3) {
                assertEquals(loud, sofa.hear(loudS, speechDb + 12), 1.0, name)
                // Nothing gets louder than it would be without the guard.
                assertEquals(minOf(chosen, voicesDb), sofa.hear(5.0, speechDb + voicesDb), 1.0, name)
            }
            assertEquals(0.0, sofa.heldDb, 1e-9)
        }
    }

    /** The gain could come back then, and they would hear nothing of their key press. */
    @Test
    fun `where nothing can be held, whoever turns anything down after quiet voices hears that`() {
        for (laterDb in 0..14) {
            val sofa = Sofa(mostHeldDb = 0.0)
            sofa.hear(400.0, speechDb + 12)
            sofa.hear(4.0, speechDb - 8)
            repeat(8) { sofa.press(2.0) }
            val before = sofa.hear(12.0, speechDb + laterDb)
            for (press in 1..3) {
                sofa.press(-2.0)
                assertEquals(before - 2 * press, sofa.hear(3.0, speechDb + laterDb), 1.0, "after press $press, sound at $laterDb dB")
            }
            sofa.hear(5.0, speechDb - 8)
            // What is loud ends up within 2 dB of normal speech, from above or from below.
            assertEquals(before - 6, sofa.hear(12.0, speechDb + laterDb), if (laterDb > 8) 4.0 else 1.0, "after more quiet voices, sound at $laterDb dB")
        }
    }

    /** Only as much as the volume has made up for has nothing to do with the voices. */
    @Test
    fun `where nothing can be held, whoever turns something loud further down than the TV was before hears that everywhere`() {
        val sofa = Sofa(mostHeldDb = 0.0)
        val loud = sofa.hear(400.0, speechDb + 12)
        val voices = sofa.hear(5.0, speechDb)
        repeat(4) { sofa.press(2.0) }
        sofa.hear(3.0, speechDb + 12)
        repeat(5) { sofa.press(-2.0) }
        assertTrue(sofa.hear(5.0, speechDb + 12) in loud - 8.5..loud - 1, "until there are voices again, it can be quieter than that")
        assertEquals(voices + 6, sofa.hear(5.0, speechDb), 1.0)
        assertTrue(sofa.hear(5.0, speechDb + 12) in loud - 5..loud - 1, "the voices are still turned down by 2 dB, and so is this")
    }

    @Test
    fun `what somebody has made up for in one app says nothing about another one`() {
        val sofa = Sofa(mostHeldDb = 0.0)
        fun turnUp(presses: Int) = repeat(presses) { sofa.press(2.0) }
        // In the one, somebody has set the voices as loud as they usually are.
        sofa.hear(400.0, speechDb + 12, "clips")
        sofa.hear(4.0, speechDb, "clips")
        turnUp(5)
        sofa.hear(5.0, speechDb + 12, "clips")
        repeat(5) { sofa.press(-2.0) }
        val clips = sofa.hear(5.0, speechDb - 7, "clips")
        // The other one is about as loud, and nobody has touched anything in it.
        val news = sofa.hear(400.0, speechDb + 12, "news").let { sofa.hear(4.0, speechDb, "news") }

        sofa.hear(60.0, speechDb + 12, "film")
        sofa.hear(4.0, speechDb - 8, "film")
        turnUp(1)
        sofa.hear(20.0, speechDb + 12, "clips")
        assertEquals(clips + 2, sofa.hear(5.0, speechDb - 7, "clips"), 1.0, "they come back to what was set there")
        sofa.hear(4.0, speechDb + 12, "news")
        sofa.press(-2.0)
        assertEquals(news, sofa.hear(4.0, speechDb, "news"), 1.0, "these are as loud as before")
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
    private inner class Sofa(
        private val meterAfterEffect: Boolean = false,
        private val speech: Boolean = false,
        private val liftDb: Double = 0.0,
        private val mostHeldDb: Double = GuardController.MOST_HELD_DB,
    ) {
        /** What the engine keeps as well, for each app. */
        private val notes = mutableMapOf<String, MadeUp>()
        private val controller = GuardController(madeUp = notes::get)
        private var nowMs = 0L
        var volumeDb = -30.0
            private set
        private val normalDb = GuardController().tick(Moment(0, protection(), rmsDb = speechDb + volumeDb, volumeDb = volumeDb)).levelBehindLimiter(speechDb + volumeDb)
        private lateinit var setting: EffectSetting
        private var shown = speechDb
        private var app = "TV"
        var isOn = true
        val heldDb get() = controller.heldDb
        val gainDb get() = setting.inputGainDb

        /** The volume was applied somewhere else than the guard has believed. */
        fun isQuieterThanItSeemed(byDb: Double) {
            controller.correctLoudness(byDb)
            volumeDb += byDb
        }

        fun press(byDb: Double, isPlaying: Boolean = true) {
            if (byDb.isFinite()) volumeDb += byDb
            controller.volumeChosen(byDb, maxOf(0.0, byDb), isPlaying, mostHeldDb)
            if (controller.isOnlyHere) notes[app] = MadeUp(controller.earnedDb, controller.missingDb, isOnlyHere = true) else notes -= app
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
        val quiet = GuardController(usual = UsualLoudness(QuietVoices(db = -4.0))).run(1.0) { Moment(it, protection(), rmsDb = speechDb - 4) }
        assertEquals(normal.limiterThresholdDb - 4, quiet.limiterThresholdDb, 0.05)
        normal.bands.zip(quiet.bands) { one, other -> assertEquals(one.thresholdDb - 4, other.thresholdDb, 0.05) }
        assertEquals(0.0, quiet.trimDb + quiet.inputGainDb, 1e-9, "the voices keep their level")
    }

    @Test
    fun `lifted voices are no longer as quiet, and the limits go up with them`() {
        val controller = GuardController(usual = UsualLoudness(QuietVoices(db = -6.0)))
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
            val attentive = GuardController(usual = UsualLoudness(QuietVoices(db = random.nextDouble(UsualLoudness.LOWEST_DB, 0.0))))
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
