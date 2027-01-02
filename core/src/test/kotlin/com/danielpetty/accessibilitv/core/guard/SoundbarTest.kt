package com.danielpetty.accessibilitv.core.guard

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Soundbars and receivers on a TV set. Most of them only know the keys of a remote control, see [Soundbar]. */
class SoundbarTest {
    private val speechDb = GuardController.SPEECH_LUFS - 2.5
    private val behind = VolumePlace.AFTER_EFFECT

    private fun tv(soundbar: Soundbar, steps: Int = 100, step: Int = steps * 2 / 5, place: VolumePlace = behind) = FakeTv(chosenStep = step, loudestStep = steps).apply {
        output = "HDMI ARC"
        volumePlace = place
        dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else mediaDb(100.0 * it / steps) }
        this.soundbar = soundbar
    }

    private fun each(test: (soundbar: Soundbar, steps: Int, step: Int) -> Unit) {
        for (soundbar in Soundbar.entries) for (steps in listOf(15, 25, 100)) for (share in listOf(10, 25, 40, 60, 80, 100)) test(soundbar, steps, maxOf(1, steps * share / 100))
    }

    @Test
    fun `the checks never touch the volume`() = each { soundbar, steps, step ->
        for (place in listOf(behind, VolumePlace.BEFORE_EFFECT)) for (meterAfter in listOf(false, true)) {
            val tv = tv(soundbar, steps, step, place).apply { meterAfterEffect = meterAfter }
            repeat(4) {
                tv.run(90.0)
                tv.restartGuard()
            }
            assertEquals(0, tv.timesSet)
            assertEquals(step, tv.soundbarStep)
            val clear = tv.dbOfStep(step) < -OutputCheck.CLEAR_DB
            val right = OutputTraits(place.takeIf { clear } ?: VolumePlace.BEFORE_EFFECT, meterAfter, heard = clear)
            // What Android turns down that far, the meter hardly hears any more.
            val isFaint = place == VolumePlace.BEFORE_EFFECT && tv.dbOfStep(step) < -40
            assertEquals(right.takeUnless { isFaint && tv.saved.outputs.isEmpty() }, tv.saved.outputs["HDMI ARC"], "step $step of $steps, $place")
        }
    }

    @Test
    fun `a film sounds as it does without the guard, and a sudden sound is held down`() = each { soundbar, steps, step ->
        for (says in listOf(false, true)) {
            val tv = tv(soundbar, steps, step).apply { reports = says }
            // Without Android's word, the guard needs a quiet moment first.
            if (!says) tv.run(40.0)
            tv.soundDb = speechDb
            tv.run(30.0)
            assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 1.0, "$soundbar, step $step of $steps, says $says")
            assertTrue(tv.roomDb(speechDb + 22) < tv.roomDb(speechDb) + 6)
            assertEquals(0, tv.timesSet)
        }
    }

    /** Nobody can say whether that helps, so the guard tries. Most soundbars get quieter by one notch, or not at all. */
    @Test
    fun `an app that goes past the protection turns a soundbar down once, or not at all`() = each { soundbar, steps, step ->
        val tv = tv(soundbar, steps, step)
        tv.run(40.0)
        tv.bypasses = true
        for (app in listOf("film", "clips", "series", "film")) {
            tv.app = app
            tv.soundDb = speechDb
            tv.run(10.0)
            tv.run(300.0) {
                val isLowered = tv.status.volumeLowered
                when (soundbar) {
                    // A single step down is what was asked for when there are only a few.
                    Soundbar.GETS_A_KEY -> assertTrue(!isLowered || steps < 100 && tv.soundbarStep == step - 1)
                    Soundbar.HEARS_NOTHING, Soundbar.GETS_A_KEY_AND_SAYS_NOTHING -> assertEquals(step > 1, isLowered)
                    Soundbar.SHOWS_ITS_NUMBER -> assertFalse(isLowered)
                }
                if (isLowered) assertTrue(tv.status.isLoweringDoubtful)
            }
            tv.soundDb = null
            tv.run(20.0)
        }
        tv.bypasses = false
        tv.app = "news"
        tv.soundDb = speechDb
        tv.run(60.0)
        assertFalse(tv.status.volumeLowered)
        assertEquals(step, tv.step)
        assertEquals(step, tv.soundbarStep, "$soundbar with $steps steps")
    }

    /** Some move by several of the TV's steps with each key press, and some take their time to say where they are. */
    @Test
    fun `evening after evening, a soundbar ends up where it was`() {
        for ((notch, ms) in listOf(1 to 50L, 1 to 300L, 1 to 2_500L, 2 to 900L, 5 to 300L, 5 to 900L)) each { soundbar, steps, step ->
            if (steps / notch < 15 || step % notch != 0) return@each
            val tv = tv(soundbar, steps, step).apply {
                soundbarNotch = notch
                soundbarMs = ms
            }
            tv.run(40.0)
            repeat(3) {
                tv.app = "film"
                tv.bypasses = true
                tv.soundDb = speechDb
                tv.run(60.0) { assertTrue(tv.soundbarStep >= step - notch) }
                tv.app = "news"
                tv.bypasses = false
                tv.run(30.0)
                tv.soundDb = null
                tv.run(20.0)
                assertEquals(step, tv.soundbarStep, "$soundbar with $steps steps, $notch at once, answers after $ms ms")
                tv.restartGuard()
            }
        }
    }

    /** For the moment of silence while the guard replaces its effect, Android presses "volume down". Some soundbars say so before it is over. */
    @Test
    fun `a soundbar that answers quickly is as loud as before after a moment of silence`() = each { soundbar, steps, step ->
        for (ms in listOf(20L, 90L, 110L, 170L, 190L, 300L)) {
            val tv = tv(soundbar, steps, step).apply { soundbarMs = ms }
            tv.soundDb = speechDb
            tv.run(40.0)
            repeat(5) {
                tv.killEffect()
                tv.run(10.0)
            }
            assertEquals(5, tv.timesMuted)
            assertEquals(step, tv.soundbarStep, "$soundbar with $steps steps, answers after $ms ms")
            assertEquals(step, tv.step, "$soundbar with $steps steps, answers after $ms ms")
        }
    }

    /** Whoever finds the TV too loud must never get it louder. */
    @Test
    fun `when the TV wakes up, it shows again who turns the sound down`() = each { soundbar, steps, step ->
        val tv = tv(soundbar, steps, step)
        // What Android turns down that far, the meter hardly hears any more.
        if (tv.dbOfStep(step) < -40) return@each
        tv.run(60.0)
        for (place in listOf(VolumePlace.BEFORE_EFFECT, behind)) {
            tv.awake = false
            tv.run(5.0)
            tv.awake = true
            tv.volumePlace = place
            tv.run(90.0)
            tv.soundDb = speechDb
            tv.run(30.0)
            val case = "$soundbar, step $step of $steps, $place"
            assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 1.0, case)
            // Close to full volume nothing can tell, and it makes hardly any difference.
            val mostDb = 6 + minOf(-tv.dbOfStep(step), OutputCheck.CLEAR_DB)
            assertTrue(tv.roomDb(speechDb + 22) < tv.roomDb(speechDb) + mostDb, "$case: ${tv.roomDb(speechDb + 22) - tv.roomDb(speechDb)} dB above speech")
            tv.soundDb = null
        }
        assertEquals(0, tv.timesSet)
    }

    @Test
    fun `volume down stays down`() = each { soundbar, steps, step ->
        for (afterMs in listOf(100, 400, 800, 1_500, 5_000)) {
            val tv = tv(soundbar, steps, step)
            tv.run(40.0)
            tv.bypasses = true
            tv.soundDb = speechDb
            while (tv.timesSet == 0 && tv.nowMs < 60_000) tv.run(0.05)
            tv.run(afterMs / 1000.0)
            tv.pressDown()
            tv.run(60.0)
            assertTrue(tv.soundbarStep < step, "$soundbar with $steps steps, pressed $afterMs ms after the guard")
        }
    }

    /** Then it looks as if the soundbar had put its own number back. */
    @Test
    fun `whoever turns a soundbar up right after the guard has turned it down is taken for the soundbar for one evening at most`() {
        val tv = tv(Soundbar.GETS_A_KEY_AND_SAYS_NOTHING, steps = 25, step = 10)
        tv.run(40.0)
        tv.bypasses = true
        tv.soundDb = speechDb
        while (tv.timesSet == 0 && tv.nowMs < 60_000) tv.run(0.05)
        tv.run(0.3)
        tv.pressUp()
        tv.run(5.0)
        fun isLoweredFor(app: String): Boolean {
            tv.app = app
            tv.run(20.0)
            return tv.status.volumeLowered
        }
        assertFalse(isLoweredFor("clips"), "the same evening")
        tv.awake = false
        tv.run(10.0)
        tv.awake = true
        assertTrue(isLoweredFor("series"), "the next evening")
    }

    /** A finer scale than that of the TV: it moves, and Android still shows the same number. */
    @Test
    fun `evening after evening, a soundbar loses two notches at most to apps that go past the protection`() {
        val tv = tv(Soundbar.SHOWS_ITS_NUMBER)
        tv.run(40.0)
        val asked = List(6) {
            val before = tv.timesSet
            tv.bypasses = true
            tv.app = "film"
            tv.soundDb = speechDb
            tv.run(60.0)
            tv.soundDb = null
            tv.app = "home"
            tv.run(20.0)
            tv.awake = false
            tv.run(60.0)
            tv.awake = true
            tv.timesSet > before
        }
        assertEquals(listOf(true, true, false, false, false, false), asked)
    }

    /** Keys pressed while the soundbar answers the guard look a lot like that answer. */
    @Test
    fun `a soundbar never ends up louder than the last key says, however quick somebody is`() {
        // At the highest step, one key up changes nothing, and the next one down does.
        for (soundbar in Soundbar.entries) for (step in listOf(10, 25)) for (gapMs in listOf(50, 150)) for (afterMs in 50..1_200 step 50) {
            val tv = tv(soundbar, steps = 25, step)
            tv.run(40.0)
            val timesBefore = tv.timesSet
            tv.bypasses = true
            tv.soundDb = speechDb
            while (tv.timesSet == timesBefore && tv.nowMs < 60_000) tv.run(0.05)
            tv.run(afterMs / 1000.0)
            tv.pressUp()
            tv.run(gapMs / 1000.0)
            tv.pressDown()
            // This looks at every moment.
            tv.run(10.0)
        }
    }

    @Test
    fun `it is no doubt that a soundbar gets quieter when Android itself turns the sound down`() {
        for (says in listOf(false, true)) {
            val tv = tv(Soundbar.HEARS_NOTHING, place = VolumePlace.BEFORE_EFFECT).apply { reports = says }
            if (!says) tv.run(60.0)
            tv.soundDb = speechDb
            tv.run(5.0)
            tv.bypasses = true
            tv.app = "clips"
            tv.run(10.0)
            assertTrue(tv.status.volumeLowered)
            assertFalse(tv.status.isLoweringDoubtful)
            // On another evening, it may be different.
            tv.awake = false
            tv.run(10.0)
            tv.awake = true
            tv.run(5.0)
            assertTrue(tv.status.volumeLowered && tv.status.isLoweringDoubtful, "says $says")
        }
    }

    /** The first film can come before the first check. Then everything is turned down twice, and whoever listens gets used to that. */
    @Test
    fun `what was turned down for nothing comes back slowly`() = each { soundbar, steps, step ->
        for ((what, happens) in listOf<Pair<String, FakeTv.() -> Unit>>("nothing" to {}, "a new start" to { restartGuard() }, "headphones" to { useHeadphones() })) {
            val tv = tv(soundbar, steps, step)
            tv.soundDb = speechDb
            tv.run(60.0)
            val before = tv.roomDb(speechDb)
            tv.soundDb = null
            tv.run(60.0)
            var seconds = 0
            for (heardS in listOf(0, 5, 55)) {
                tv.happens()
                tv.soundDb = null
                tv.run(1.0)
                tv.soundDb = speechDb
                repeat(heardS) {
                    tv.run(1.0) {
                        val louderDb = tv.roomDb(speechDb) - before
                        assertTrue(louderDb < 1.2 + seconds, "$soundbar, step $step of $steps, $what in between: $louderDb dB louder after $seconds s")
                    }
                    seconds++
                }
            }
            assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 1.0, "$soundbar, step $step of $steps, $what in between")
            assertEquals(step, tv.soundbarStep)
            assertEquals(emptyMap<String, Double>(), tv.saved.comesBack)
            if (what != "headphones") assertEquals(0, tv.timesSet)
        }
    }

    private fun FakeTv.useHeadphones() {
        val before = soundbar
        soundbar = null
        output = "Bluetooth"
        run(20.0)
        output = "HDMI ARC"
        soundbar = before
    }

    /** The checks in [FakeTv.run] have to hold all the time: nothing ever gets louder than it would be without the guard. */
    @Test
    fun `whatever happens, a soundbar stays about as loud as the person wants it`() {
        for (seed in 0 until 300) {
            val random = Random(seed)
            val steps = listOf(15, 25, 100).random(random)
            val tv = tv(Soundbar.entries.random(random), steps, random.nextInt(2, steps + 1), listOf(behind, VolumePlace.BEFORE_EFFECT).random(random))
            tv.meterAfterEffect = random.nextInt(4) == 0
            tv.reports = random.nextBoolean()
            var notches = 1
            repeat(40) {
                val event = random.nextInt(14)
                // Whoever mutes the TV just when the soundbar answers the guard gets it back a notch quieter, and so it is
                // when the guard dies just then. That is rare, and louder it never gets.
                if (event in listOf(10, 12) && tv.nowMs - tv.setAtMs < 1_000) notches++
                when (event) {
                    0, 1 -> tv.soundDb = null
                    2, 3 -> tv.soundDb = speechDb + random.nextDouble(-15.0, 20.0)
                    4, 5 -> tv.bypasses = !tv.bypasses
                    6 -> tv.app = listOf("film", "clips", "news").random(random)
                    // With a remote control, nobody gets to a certain number while the soundbar still answers the guard.
                    7 -> if (tv.nowMs - tv.setAtMs > 3_000) tv.choose(random.nextInt(1, steps + 1))
                    8 -> tv.pressUp()
                    9 -> tv.pressDown()
                    10 -> tv.pressMute()
                    11 -> tv.killEffect()
                    12 -> tv.restartGuard()
                    13 -> tv.isInput = !tv.isInput
                }
                tv.run(listOf(random.nextDouble(0.05, 1.5), random.nextDouble(1.0, 30.0)).random(random))
                assertTrue(tv.soundbarStep >= tv.settledOnSoundbar - notches, "seed $seed, ${tv.soundbar}: the person left it at ${tv.settledOnSoundbar}, and it is at ${tv.soundbarStep}")
            }
        }
    }
}
