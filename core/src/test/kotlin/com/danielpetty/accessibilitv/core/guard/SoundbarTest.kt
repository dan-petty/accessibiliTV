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

    /** Nobody can say whether that helps, so the guard tries. A soundbar that takes numbers does get quieter. */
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
                    Soundbar.HEARS_NOTHING -> assertEquals(step > 1, isLowered)
                    Soundbar.SHOWS_ITS_NUMBER -> assertFalse(isLowered)
                }
                if (isLowered) assertTrue(tv.status.isLoweringDoubtful)
            }
            tv.soundDb = null
            tv.run(20.0)
        }
        assertTrue(tv.soundbarStep >= step - 1, "$soundbar went from $step to ${tv.soundbarStep} of $steps")
        tv.bypasses = false
        tv.app = "news"
        tv.soundDb = speechDb
        tv.run(60.0)
        assertFalse(tv.status.volumeLowered)
        if (soundbar != Soundbar.GETS_A_KEY) assertEquals(step, tv.step)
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
        }
    }

    /** The first film can come before the first check. Then everything is turned down twice, and whoever listens gets used to that. */
    @Test
    fun `what was turned down for nothing comes back slowly`() = each { soundbar, steps, step ->
        val tv = tv(soundbar, steps, step)
        tv.soundDb = speechDb
        tv.run(60.0)
        val before = tv.roomDb(speechDb)
        tv.soundDb = null
        tv.run(60.0)
        tv.soundDb = speechDb
        var seconds = 0
        repeat(60) {
            tv.run(1.0) { assertTrue(tv.roomDb(speechDb) < before + 2.0 + seconds, "$soundbar, step $step of $steps: ${tv.roomDb(speechDb) - before} dB louder after $seconds s") }
            seconds++
        }
        assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 1.0, "$soundbar, step $step of $steps")
        assertEquals(step, tv.soundbarStep)
        assertEquals(0, tv.timesSet)
    }

    /** The checks in [FakeTv.run] have to hold all the time: nothing ever gets louder than the person wants it. */
    @Test
    fun `whatever happens, a soundbar stays about as loud as the person wants it`() {
        for (seed in 0 until 200) {
            val random = Random(seed)
            val steps = listOf(15, 25, 100).random(random)
            val tv = tv(Soundbar.entries.random(random), steps, random.nextInt(2, steps + 1), listOf(behind, VolumePlace.BEFORE_EFFECT).random(random))
            tv.meterAfterEffect = random.nextInt(4) == 0
            tv.reports = random.nextBoolean()
            var starts = 1
            repeat(40) {
                when (random.nextInt(12)) {
                    0, 1 -> tv.soundDb = null
                    2, 3 -> tv.soundDb = speechDb + random.nextDouble(-15.0, 20.0)
                    4, 5 -> tv.bypasses = !tv.bypasses
                    6 -> tv.app = listOf("film", "clips", "news").random(random)
                    7 -> tv.choose(random.nextInt(1, steps + 1))
                    8 -> tv.pressUp()
                    9 -> tv.pressMute()
                    10 -> tv.killEffect()
                    11 -> {
                        starts++
                        tv.restartGuard()
                    }
                }
                tv.run(listOf(random.nextDouble(0.05, 1.5), random.nextDouble(1.0, 30.0)).random(random))
                assertTrue(tv.soundbarStep >= tv.chosen - starts, "seed $seed, ${tv.soundbar}: the person chose ${tv.chosen}, and it is at ${tv.soundbarStep} after $starts starts")
            }
        }
    }
}
