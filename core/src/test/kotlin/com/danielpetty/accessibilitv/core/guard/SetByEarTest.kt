package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.Protection
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Subtitles
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * When a quieter video follows a loud one, the guard still turns the TV down for a while, and somebody turns it up. That brings
 * back what was turned down, so the volume is higher than it has to be. The guard makes up for that until the next pause.
 */
class SetByEarTest {
    private val speechDb = GuardController.SPEECH_LUFS - 2.5
    private val known = GuardMemory(outputs = listOf("HDMI", "Bluetooth").associateWith { OutputTraits(heard = true) })
    private val knownSoundbar = GuardMemory(outputs = mapOf("HDMI" to OutputTraits(VolumePlace.AFTER_EFFECT, heard = true)))

    private fun FakeTv.connect(soundbar: Soundbar) {
        volumePlace = VolumePlace.AFTER_EFFECT
        this.soundbar = soundbar
    }

    /** The TV after ten loud minutes and the first seconds of something quieter. */
    private fun tv(memory: GuardMemory = known, chosenStep: Int = 8, change: FakeTv.() -> Unit = {}) = FakeTv(memory, chosenStep).apply {
        change()
        soundDb = speechDb + 12
        run(600.0)
        soundDb = speechDb
        run(4.0)
    }

    private fun FakeTv.press(steps: Int) = repeat(abs(steps)) {
        if (steps > 0) pressUp() else pressDown()
        run(0.3)
    }

    /** From now on, the sound goes to the [bar] on HDMI, or to something that Android turns down itself. */
    private fun FakeTv.listenOn(name: String, bar: Soundbar) {
        play(null, 2.0)
        output = name
        if (name == "HDMI") {
            connect(bar)
        } else {
            volumePlace = VolumePlace.BEFORE_EFFECT
            soundbar = null
        }
        // By then the guard knows who sets the volume there.
        play(null, 45.0)
    }

    /** Somebody makes up for 8 of the 12 dB. */
    private fun FakeTv.turnUp() = apply {
        repeat(4) {
            pressUp()
            run(0.3)
        }
        assertEquals(12, step)
    }

    private fun FakeTv.play(db: Double?, seconds: Double) {
        soundDb = db
        run(seconds)
    }

    private fun FakeTv.sleep(hours: Double) {
        play(null, 1.0)
        awake = false
        run(5.0)
        nowMs += (hours * 3_600_000).toLong()
        run(1.0)
        awake = true
    }

    /** How loud voices and a sudden scream are in the room right now. */
    private fun FakeTv.heard() = listOf(speechDb, speechDb + 22).map(::roomDb)

    /** The same once they have gone to this [step] on the home screen, and back to the app. */
    private fun FakeTv.heardAt(step: Int): List<Double> {
        val before = app
        play(null, 2.0)
        app = "home"
        press(step - this.step)
        app = before
        play(speechDb, 10.0)
        return heard()
    }

    /** For the guard, these voices are a little quiet. So it holds a scream down further and further, by up to 2 dB in some minutes. */
    private fun assertSame(expected: List<Double>, tv: FakeTv, what: String) {
        val (voices, scream) = tv.heard()
        assertTrue(abs(voices - expected[0]) < 0.3 && scream in expected[1] - 2.3..expected[1] + 0.3, "$what: voices and a scream at $voices and $scream dB instead of $expected")
    }

    private fun assertNoLouder(than: List<Double>, tv: FakeTv, what: String) {
        // Before the first step of a new guard, nobody can do anything about that.
        if (tv.effectInPlace) assertTrue(tv.heard().zip(than).all { (now, before) -> now <= before + 0.3 }, "$what: voices and a scream at ${tv.heard()} dB instead of $than")
    }

    @Test
    fun `the voices get louder at once, and nothing else`() {
        for (isBehind in listOf(false, true)) for (quietDb in listOf(0.0, -6.0)) for (waitS in listOf(1.0, 40.0)) {
            val tv = tv(GuardMemory(outputs = mapOf("HDMI" to OutputTraits(meterAfterEffect = isBehind, heard = true)))) { meterAfterEffect = isBehind }
            val (_, scream) = tv.heard()
            tv.play(speechDb + quietDb, waitS)
            val (voices) = tv.heard()
            val name = "meter behind the effect: $isBehind, voices at $quietDb dB for $waitS s"
            val gainDb = tv.status.gainDb
            tv.turnUp()
            assertEquals(gainDb + 8, tv.status.gainDb, 0.3, "$name: nobody would say that these voices are turned down")
            assertSame(listOf(voices + 8, scream), tv, "$name, right after that")
            tv.run(60.0)
            assertSame(listOf(voices + 8, scream), tv, "$name, a minute later")
        }
    }

    /** The guard turns these voices down further for a while, or not at all. After that they are as loud as before. */
    @Test
    fun `once something loud is over, a scream is no louder than before it`() {
        val detours = mapOf<String, FakeTv.() -> Unit>(
            "a loud scene" to { play(speechDb + 14, 15.0) },
            "a moment without the protection" to {
                settings = Settings(Protection(enabled = false))
                play(speechDb, 10.0)
                settings = Settings()
            },
        )
        for ((what, detour) in detours) for (isSoundbar in listOf(false, true)) for (keys in 1..5) {
            val tv = if (isSoundbar) tv(knownSoundbar) { connect(Soundbar.GETS_A_KEY) } else tv()
            tv.press(keys)
            tv.play(speechDb, 300.0)
            val (voices, scream) = tv.heard()
            tv.detour()
            tv.play(speechDb, 3.0)
            val (voicesNow, screamNow) = tv.heard()
            val name = "$what, soundbar $isSoundbar, $keys keys: voices and a scream at $voicesNow and $screamNow dB instead of $voices and $scream"
            assertTrue(abs(voicesNow - voices) < 0.3 && screamNow < scream + 0.6, name)
        }
    }

    /** For the lowest steps of some outputs, Android knows no level at all. Then nobody can say how much a key press has changed. */
    @Test
    fun `steps without a level change nothing`() {
        val tv = tv { dbOfStep = { if (it < 3) Double.NEGATIVE_INFINITY else 2.0 * (it - FakeTv.LOUDEST_STEP) } }
        val before = tv.heard()
        tv.play(null, 1.0)
        tv.choose(1)
        tv.play(speechDb, 1.0)
        for (step in listOf(2, 5, 8)) {
            tv.choose(step)
            tv.run(1.0)
        }
        assertEquals(before[0], tv.heard()[0], 0.3)
        assertNoLouder(before, tv, "back at the same step")

        // What is held stays held as well.
        tv.turnUp()
        val higher = tv.heard()
        tv.choose(2)
        tv.play(null, 5.0)
        assertEquals(2, tv.step)
        tv.choose(12)
        tv.play(speechDb, 5.0)
        assertSame(higher, tv, "back at the higher step")
    }

    /** Sums of such levels are off by a hair. */
    @Test
    fun `in a pause, the volume goes back to the very number from before, whatever a step is worth`() {
        for (stepDb in listOf(0.7, 17 / 12.0, 23 / 12.0)) {
            val tv = tv { dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else stepDb * (it - FakeTv.LOUDEST_STEP) } }
            repeat(10) {
                tv.app = "app $it"
                tv.play(speechDb + 12, 300.0)
                tv.play(speechDb, 4.0)
                tv.press(1 + it % 5)
                tv.play(null, 5.5)
                assertEquals(8, tv.step, "$stepDb dB a step, app $it")
            }
        }
    }

    /** Neither in the same app nor in another one, and however often loud and quiet videos take turns. */
    @Test
    fun `whatever plays later is no louder than it was before somebody turned the TV up`() {
        fun whatever(db: Double) = FakeTv(known, chosenStep = 8).apply { play(db, 600.0) }.run { heard() + roomDb(db) }
        val (voices, scream) = whatever(speechDb)
        val loud = whatever(speechDb + 12).last()
        for (app in listOf("film", "news", "home")) for (pauseS in listOf(0.0, 3.0)) {
            val tv = tv().turnUp()
            repeat(3) {
                val name = "$app after a pause of $pauseS s, for the ${it + 1}. time"
                tv.play(null, pauseS)
                tv.app = app
                tv.play(speechDb + 12, 30.0)
                assertTrue(tv.roomDb(speechDb + 12) < loud + 0.5, "$name: a loud video at ${tv.roomDb(speechDb + 12)} instead of $loud dB")
                tv.play(speechDb, 5.0)
                assertNoLouder(listOf(voices, scream), tv, name)
                tv.play(null, pauseS)
                tv.app = "film"
                tv.play(speechDb, 5.0)
            }
            assertEquals(if (pauseS > 0) 8 else 12, tv.step)
        }
    }

    /** The gain comes from something louder. With all of it back, this would have to be turned down again at once. */
    @Test
    fun `whoever turns up something that is only a little too quiet hears every key press`() {
        val tv = tv()
        tv.play(speechDb + 8, 5.0)
        val before = tv.roomDb(speechDb + 8)
        for (presses in 1..5) {
            tv.pressUp()
            tv.run(1.0)
            assertEquals(before + 2 * presses, tv.roomDb(speechDb + 8), 0.5, "$presses presses")
        }
    }

    /** Whatever goes past the guard before the next pause is louder by that much. */
    @Test
    fun `the volume makes up for no more than 12 dB`() {
        val tv = FakeTv(known, chosenStep = 5)
        tv.play(speechDb + 20, 600.0)
        tv.play(speechDb, 4.0)
        val (voices) = tv.heard()
        repeat(8) {
            tv.pressUp()
            tv.run(0.3)
        }
        tv.run(5.0)
        assertEquals(voices + 16, tv.heard()[0], 0.3)
        assertEquals(-12.0, tv.saved.held["HDMI"]!!.db, 0.3)
        tv.play(null, 3.0)
        assertEquals(7, tv.step)
        tv.play(speechDb, 5.0)
        assertEquals(voices + 16, tv.heard()[0], 0.3)
    }

    /** There, the very first key press is one too many. But they have set that app by ear all the same. */
    @Test
    fun `whoever has made up for 12 dB already sets the next app by ear as well`() {
        val tv = FakeTv(known, chosenStep = 5)
        for ((app, steps) in listOf("film" to 6, "clips" to 2)) {
            tv.app = app
            tv.play(speechDb + 20, 600.0)
            tv.play(speechDb, 4.0)
            tv.press(steps)
            tv.run(5.0)
            assertEquals(-12.0, tv.saved.held["HDMI"]!!.db, 0.3)
            assertTrue(app in tv.saved.setByEar, app)
        }
    }

    /** Nobody can turn the TV up any further there. */
    @Test
    fun `at the highest volume, the next pause makes room to go on`() {
        val tv = tv(chosenStep = FakeTv.LOUDEST_STEP - 2)
        val (voices) = tv.heard()
        repeat(2) { tv.pressUp() }
        tv.run(5.0)
        assertEquals(FakeTv.LOUDEST_STEP, tv.step)
        assertEquals(voices + 4, tv.heard()[0], 0.3)
        tv.play(null, 3.0)
        assertEquals(FakeTv.LOUDEST_STEP - 2, tv.step)
        tv.play(speechDb, 5.0)
        repeat(2) { tv.pressUp() }
        tv.run(5.0)
        assertEquals(voices + 8, tv.heard()[0], 0.3)
    }

    @Test
    fun `in the next pause the volume goes back, and everything sounds the same`() {
        // Android's own curve, two steps that are exactly as far apart as four key presses, and some that are not.
        for (dbOf in listOf<(Int) -> Double>({ mediaDb(it * 100.0 / FakeTv.LOUDEST_STEP) }, { 2.0 * (it - 20) }, { 3.4 * (it - 20) }, { 3.6 * (it - 20) })) {
            val tv = tv { dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else dbOf(it) } }
            tv.turnUp()
            tv.run(5.0)
            val before = tv.heard()
            tv.play(null, 0.9)
            assertEquals(12, tv.step, "a silence between two words is no pause")
            tv.run(1.0)
            assertTrue(tv.step in 8..10, "step ${tv.step}")
            assertEquals(1, tv.timesSet)
            tv.play(speechDb, 5.0)
            assertSame(before, tv, "after the pause")
            assertEquals(0, tv.timesMuted)
        }
    }

    /** The level of a step is rarely a round number, and what is held is the difference between two of them. */
    @Test
    fun `whoever makes up for less than was turned down finds the old number after the next pause`() {
        for (step in 4..16) for (presses in 1..3) {
            val tv = tv(chosenStep = step) { dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else mediaDb(it * 100.0 / FakeTv.LOUDEST_STEP) } }
            repeat(presses) { tv.pressUp() }
            tv.run(1.0)
            tv.play(null, 4.0)
            assertEquals(step, tv.step, "after $presses presses")
        }
    }

    /** The check measures how the sound follows the volume, so that must not change for any other reason. */
    @Test
    fun `new headphones are checked when the volume has gone back`() {
        val measuredMs = listOf(false, true).map { isTurnedUp ->
            val tv = tv(GuardMemory(outputs = mapOf("HDMI" to OutputTraits(heard = true))))
            tv.output = "Bluetooth"
            tv.run(3.0)
            if (isTurnedUp) tv.turnUp() else tv.run(1.2)
            tv.soundDb = null
            val sinceMs = tv.nowMs
            while (tv.saved.outputs["Bluetooth"]?.heard != true) tv.run(0.05)
            (tv.nowMs - sinceMs).also {
                tv.run(20.0)
                assertEquals(8, tv.step)
            }
        }
        assertEquals(measuredMs[0] + 4_000, measuredMs[1], "the new number has to stay for a moment first")
    }

    @Test
    fun `a video that starts just when the volume goes back begins softly and is as loud as before two seconds later`() {
        for (waitS in listOf(1.0, 1.05, 1.5, 2.0, 3.0, 4.0, 4.05, 4.1)) {
            val tv = tv().turnUp()
            tv.run(5.0)
            val before = tv.heard()
            tv.play(null, waitS)
            tv.soundDb = speechDb
            tv.run(2.5) { assertNoLouder(before, tv, "after $waitS s") }
            assertSame(before, tv, "a pause of $waitS s")
        }
    }

    @Test
    fun `a guard that starts again makes up for as much as before`() {
        for (waitS in listOf(0.0, 0.05, 30.0)) for (isTurnedDown in listOf(false, true)) for (lateMs in listOf(0L, 50L, 700L)) {
            val tv = tv().turnUp()
            val before = tv.heard()
            tv.run(waitS)
            tv.tellsLateMs = lateMs
            tv.restartGuard {
                if (!isTurnedDown) return@restartGuard emptyMap()
                // Without the guard, the TV would be as loud as its volume says.
                tv.turnDownWithoutGuard().also { assertEquals(mapOf("HDMI" to LoweredVolume(12, 5, forNobody = true)), it) }
            }
            val name = "$waitS s after the last key, turned down in the meantime: $isTurnedDown, told after $lateMs ms"
            tv.run(6.0) { assertNoLouder(before, tv, name) }
            assertSame(before, tv, name)
            assertEquals(12, tv.step, name)
        }
    }

    /** As long as nobody knows who sets the volume there, nothing is levelled, and the gain from the TV stays as it is. */
    @Test
    fun `on headphones that are still unknown, a guard that starts again makes up for as much as before as well`() {
        val tv = tv(GuardMemory(outputs = mapOf("HDMI" to OutputTraits(heard = true))))
        tv.output = "Bluetooth"
        tv.run(3.0)
        val (voices) = tv.heard()
        tv.turnUp()
        val before = tv.heard()
        assertEquals(voices + 8, before[0], 0.3)
        tv.restartGuard()
        tv.run(6.0) { assertNoLouder(before, tv, "the guard has started again") }
        assertSame(before, tv, "after a restart")
    }

    /** Then it goes back up in one big jump, and the effect hides that. Behind it, a meter hears nothing for a moment. */
    @Test
    fun `a TV that was turned down without the guard is not left silent`() {
        for (isBehind in listOf(false, true)) for (dbPerStep in listOf(3.0, 3.4)) {
            val memory = known.copy(outputs = mapOf("HDMI" to OutputTraits(meterAfterEffect = isBehind, heard = true)))
            val tv = tv(memory) {
                meterAfterEffect = isBehind
                dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else dbPerStep * (it - 24) }
            }
            tv.turnUp()
            tv.run(5.0)
            val before = tv.heard()
            tv.restartGuard { tv.turnDownWithoutGuard() }
            val name = "meter behind the effect: $isBehind, $dbPerStep dB per step"
            tv.run(3.0) { assertNoLouder(before, tv, name) }
            assertEquals(12, tv.step, name)
            assertSame(before, tv, name)
        }
    }

    @Test
    fun `whoever turns the TV up while it is turned down hears that`() {
        for ((pauseS, step) in listOf(0.3 to 7, 0.05 to 7, 0.05 to 11)) {
            val tv = tv().turnUp()
            tv.run(5.0)
            val (voices) = tv.heard()
            tv.bypasses = true
            tv.run(10.0)
            assertEquals(5, tv.step)
            while (tv.step < step) {
                tv.pressUp()
                tv.run(pauseS)
            }
            tv.run(3.0)
            tv.bypasses = false
            tv.run(10.0)
            assertEquals(step, tv.step)
            assertEquals(voices + 2 * (step - 8), tv.heard()[0], 0.3, "nothing is held any more, and before it was as loud as with step 8")
        }
    }

    /** Whoever turns the TV up for quiet voices does not want anything else to become louder, see [UsualLoudness.turnedUp]. */
    @Test
    fun `whoever turns the TV further up than before while it is turned down does not get a louder scream`() {
        val tv = tv()
        tv.play(speechDb - 6, 5.0)
        tv.turnUp()
        tv.run(5.0)
        val (_, scream) = tv.heard()
        tv.bypasses = true
        tv.run(10.0)
        assertEquals(5, tv.step)
        repeat(5) {
            tv.pressUp()
            tv.run(0.3)
        }
        tv.bypasses = false
        tv.run(10.0)
        assertEquals(10, tv.step, "two more than before it was turned down")
        assertTrue(tv.heard()[1] < scream + 0.5, "a scream at ${tv.heard()[1]} instead of $scream dB")
    }

    /** In a pause, the volume would go down once more. Until the guard knows about the first time, it seems to be somebody's choice. */
    @Test
    fun `a guard that hears much later what happened without it makes up for as much as before as well`() {
        for (lateMs in listOf(5_000L, 30_000L)) {
            val tv = tv().turnUp()
            tv.run(60.0)
            val before = tv.heard()
            tv.tellsLateMs = lateMs
            tv.restartGuard { tv.turnDownWithoutGuard() }
            tv.run(3.0)
            tv.play(null, 2.0)
            tv.play(speechDb, 60.0)
            assertEquals(12, tv.step, "told after $lateMs ms")
            assertSame(before, tv, "told after $lateMs ms")
        }
    }

    /** By more than was held. So with the lower volume, there is nothing left to hold, and the note from before is still needed. */
    @Test
    fun `however far the TV is turned down when the guard dies again, the next one makes up for as much as before`() {
        for (isWatched in listOf(true, false)) {
            val tv = tv()
            tv.pressUp()
            tv.run(5.0)
            val before = tv.heard()
            if (isWatched) {
                tv.tellsLateMs = 30_000
                tv.restartGuard { tv.turnDownWithoutGuard() }
                tv.run(10.0)
            } else {
                tv.bypasses = true
                tv.reports = true
                tv.run(700.0)
            }
            assertEquals(5, tv.step)
            tv.restartGuard()
            tv.run(5.0)
            tv.bypasses = false
            tv.run(60.0) { assertNoLouder(before, tv, "turned down without the guard: $isWatched") }
            assertEquals(9, tv.step, "turned down without the guard: $isWatched")
            assertSame(before, tv, "turned down without the guard: $isWatched")
        }
    }

    @Test
    fun `whoever turns the TV down while the guard is gone and back up much later hears that`() {
        val tv = tv().turnUp()
        tv.run(60.0)
        val (voices) = tv.heard()
        tv.restartGuard {
            tv.choose(8)
            emptyMap()
        }
        tv.run(700.0)
        assertEquals(voices, tv.heard()[0], 0.3, "nothing is held at step 8")
        tv.restartGuard {
            tv.choose(12)
            emptyMap()
        }
        tv.run(5.0)
        assertEquals(voices + 8, tv.heard()[0], 0.3, "and nothing at step 12")
    }

    /** By then, the new guard has turned the TV further down for an app that goes past it. */
    @Test
    fun `a guard that hears late what happened without it makes up for as much as before`() {
        for (lateMs in listOf(0L, 500L, 1_500L, 5_000L)) for (diesAgain in listOf(false, true)) {
            val tv = tv().turnUp()
            tv.run(5.0)
            val before = tv.heard()
            tv.bypasses = true
            tv.reports = true
            tv.tellsLateMs = lateMs
            tv.restartGuard { tv.turnDownWithoutGuard() }
            tv.run(3.0)
            if (diesAgain) tv.restartGuard()
            tv.run(10.0)
            val name = "told after $lateMs ms, dies again after 3 s: $diesAgain"
            assertTrue(tv.step < 6, name)
            tv.bypasses = false
            tv.run(10.0) { assertNoLouder(before, tv, name) }
            assertEquals(12, tv.step, name)
            assertSame(before, tv, name)
        }
    }

    /** With the old number, everything has to sound as it did. */
    @Test
    fun `a TV that takes back its number after it was turned down does not get louder than it was`() {
        for (afterMs in listOf(50L, 300L, 2_000L)) for (isWatched in listOf(false, true)) {
            val tv = tv().turnUp()
            tv.run(5.0)
            val before = tv.heard()
            if (isWatched) {
                tv.restartGuard { tv.turnDownWithoutGuard() }
                // Until something plays that comes through, the guard waits.
                tv.bypasses = true
            } else {
                tv.bypasses = true
                while (tv.step == 12) tv.run(0.05)
            }
            tv.run(afterMs / 1000.0)
            assertEquals(5, tv.step)
            tv.leaveTurnedDown(12)
            // It takes a moment to be sure that this has nothing to do with another output.
            tv.run(0.3)
            tv.bypasses = false
            val name = "after $afterMs ms, turned down without the guard: $isWatched"
            assertNoLouder(before, tv, name)
            tv.run(5.0) { assertNoLouder(before, tv, name) }
            assertEquals(12, tv.step, name)
            assertSame(before, tv, name)
        }
    }

    @Test
    fun `whoever turns the TV down while the guard is gone does not find it even quieter afterwards`() {
        val tv = tv().turnUp()
        val before = tv.heard()
        for (step in listOf(11, 8, 6)) {
            tv.restartGuard {
                tv.choose(step)
                emptyMap()
            }
            tv.run(3.0)
            val expected = minOf(before[0], speechDb + tv.volumeDb(step) - 2)
            assertEquals(expected, tv.heard()[0], 0.5, "step $step")
        }
    }

    /** At most 12 dB are held. With the volume lower by that much, it still makes up for the rest. */
    @Test
    fun `nor louder, when they had to make up for more than can be held`() {
        val tv = FakeTv(known, chosenStep = 8)
        tv.play(speechDb + 22, 600.0)
        tv.play(speechDb, 4.0)
        tv.press(8)
        tv.run(5.0)
        val (before) = tv.heard()
        for (step in listOf(12, 10)) {
            tv.restartGuard {
                tv.choose(step)
                emptyMap()
            }
            tv.run(5.0)
            assertEquals(before, tv.heard()[0], 0.5, "step $step")
        }
    }

    @Test
    fun `a TV that is muted while the guard starts comes back as loud as before`() {
        val tv = tv().turnUp()
        tv.run(1.0)
        val before = tv.heard()
        tv.pressMute()
        tv.run(1.0)
        tv.restartGuard()
        tv.run(5.0)
        tv.pressMute()
        tv.run(0.1)
        assertSame(before, tv, "unmuted")
    }

    @Test
    fun `whoever turns a muted TV down while the guard is gone does not find it even quieter afterwards`() {
        for (isMutedBefore in listOf(false, true)) {
            val tv = tv().turnUp()
            tv.run(1.0)
            val before = tv.heard()
            if (isMutedBefore) tv.pressMute()
            tv.run(1.0)
            tv.restartGuard {
                tv.choose(8)
                if (!isMutedBefore) tv.pressMute()
                emptyMap()
            }
            tv.run(5.0)
            if (!isMutedBefore) tv.pressMute()
            tv.run(3.0)
            assertEquals(before[0], tv.heard()[0], 0.3, "at step 8, muted before the guard was gone: $isMutedBefore")
        }
    }

    @Test
    fun `without the guard, the TV is as loud as it was before somebody turned it up`() {
        // Before the volume goes back in a pause, just after that, and when that is certain.
        for (pauseS in listOf(0.0, 1.05, 2.0, 6.0)) {
            val tv = tv().turnUp()
            tv.play(null, pauseS)
            tv.engine.stop()
            assertEquals(8, tv.step, "after a pause of $pauseS s")
            assertTrue(tv.saved.held.isEmpty())
        }
    }

    @Test
    fun `headphones have a volume of their own`() {
        for (isRestarted in listOf(false, true)) {
            val tv = tv().turnUp()
            tv.run(2.0)
            val before = tv.heard()
            tv.output = "Bluetooth"
            if (isRestarted) tv.restartGuard()
            tv.run(5.0)
            assertEquals(8, tv.step)
            assertEquals(before[0], tv.heard()[0], 0.3, "at step 8, the voices are where step 12 has taken them on the TV")
            tv.output = "HDMI"
            if (isRestarted) tv.restartGuard()
            tv.run(5.0)
            assertSame(before, tv, "back on the TV")
        }
    }

    @Test
    fun `headphones that connect just when the volume goes back on the TV are as loud as before`() {
        val tv = tv {
            // Until they are measured again, nothing is levelled there.
            output = "Bluetooth"
            run(30.0)
        }
        fun heardOn(output: String): List<Double> {
            tv.output = output
            tv.play(speechDb, 5.0)
            return tv.heard()
        }
        tv.turnUp()
        tv.output = "HDMI"
        tv.play(speechDb + 12, 600.0)
        tv.play(speechDb, 4.0)
        tv.turnUp()
        val onHeadphones = heardOn("Bluetooth")
        val onTv = heardOn("HDMI")
        tv.soundDb = null
        while (tv.step == 12) tv.run(0.05)
        val lowered = tv.step
        heardOn("Bluetooth")
        assertSame(onHeadphones, tv, "on headphones")
        heardOn("HDMI")
        assertEquals(lowered, tv.step)
        assertSame(onTv, tv, "back on the TV")
    }

    /** Until then, they may still say that they set their volume themselves. */
    @Test
    fun `headphones that have just connected keep their volume for ten seconds`() {
        val tv = tv {
            // Until they are measured again, nothing is levelled there.
            output = "Bluetooth"
            run(30.0)
        }
        tv.turnUp()
        tv.run(5.0)
        tv.output = "HDMI"
        tv.play(null, 5.0)
        tv.output = "Bluetooth"
        tv.run(9.0)
        assertEquals(12, tv.step)
        tv.run(2.0)
        assertEquals(8, tv.step)
    }

    @Test
    fun `a TV that wants to keep its number does`() {
        for ((shows, afterMs) in listOf(12 to 0L, 12 to 300L, 11 to 300L, 12 to 2_500L)) {
            val tv = tv().turnUp()
            tv.run(5.0)
            val before = tv.heard()
            repeat(3) {
                tv.soundDb = null
                tv.run(20.0) { if (tv.step < shows && tv.nowMs - tv.setAtMs >= afterMs) tv.leaveTurnedDown(shows) }
                tv.play(speechDb, 5.0)
                assertSame(before, tv, "the TV shows $shows again after $afterMs ms")
            }
            assertEquals(shows, tv.step)
            assertTrue(tv.timesSet <= 3, "once is enough: ${tv.timesSet}")
        }
    }

    @Test
    fun `a TV that takes back its number when the next video has begun does not get louder`() {
        val tv = tv().turnUp()
        tv.run(5.0)
        val before = tv.heard()
        tv.soundDb = null
        while (tv.step == 12) tv.run(0.05)
        tv.play(speechDb, 0.3)
        tv.leaveTurnedDown(12)
        tv.run(3.0) { assertNoLouder(before, tv, "the number is back") }
        assertSame(before, tv, "the number is back")
    }

    /** A key says how loud the voices should be, and each loud scene used to take a little of that away again. */
    @Test
    fun `after a key press, loud scenes do not make the voices quieter and quieter`() {
        for ((soundbar, presses) in listOf(null to 1, Soundbar.SHOWS_ITS_NUMBER to 2)) for (quietDb in listOf(-4.0, -10.0)) {
            val tv = FakeTv(if (soundbar == null) known else knownSoundbar, chosenStep = 8)
            if (soundbar != null) tv.connect(soundbar)

            /** How loud the voices are a few seconds after a loud scene, and at the end of the minute. */
            fun minuteOfFilm(loudDb: Double, presses: Int = 0): List<Double> {
                tv.play(speechDb + loudDb, 10.0)
                tv.play(speechDb + quietDb, 3.0)
                repeat(presses) {
                    tv.pressUp()
                    tv.run(0.4)
                }
                tv.run(3.0)
                val soon = tv.roomDb(speechDb + quietDb)
                tv.run(44.0)
                return listOf(soon, tv.roomDb(speechDb + quietDb))
            }
            repeat(5) { minuteOfFilm(loudDb = 15.0) }
            val chosen = minuteOfFilm(loudDb = 15.0, presses)
            val later = List(60) { minuteOfFilm(loudDb = 15.0 + it % 6) }
            for (minute in later) for ((now, atFirst) in minute.zip(chosen)) {
                assertEquals(atFirst, now, 1.0, "$presses presses, soundbar: $soundbar, voices at $quietDb dB: $chosen and later ${later.first()} to ${later.last()}")
            }
        }
    }

    /** Many people need a moment to find the key. It is not about the voices after the scene, which can hardly be heard yet. */
    @Test
    fun `whoever turns the TV down just after a loud scene has changed nothing but the volume`() {
        for (soundbar in listOf(null, Soundbar.GETS_A_KEY, Soundbar.SHOWS_ITS_NUMBER)) for (memory in listOf(GuardMemory(), setBefore)) for (quietDb in listOf(0.0, -4.0, -10.0)) for (seconds in listOf(0.5, 1.3, 2.0, 5.0, 20.0)) {
            val (pressed, not) = listOf(-3, 0).map { steps ->
                FakeTv(memory.copy(outputs = (if (soundbar == null) known else knownSoundbar).outputs), chosenStep = 10).apply {
                    if (soundbar != null) connect(soundbar)
                    play(speechDb + quietDb, 60.0)
                    play(speechDb + 20, 20.0)
                    play(speechDb + quietDb, seconds)
                    press(steps)
                    if (steps == 0) run(0.9)
                }
            }
            for (after in listOf(5.0, 300.0)) {
                for (tv in listOf(pressed, not)) tv.run(after)
                for ((now, before) in pressed.heard() zip not.heard()) assertEquals(before - 6, now, 0.5, "soundbar: $soundbar, ${memory.gains}, voices at $quietDb dB, $seconds s after the scene and $after s after that")
            }
        }
    }

    /** Quiet voices only come back as far as somebody has set them. Normal ones must not get stuck down there. */
    @Test
    fun `whoever presses a key while somebody speaks quietly hears normal voices after that as before`() {
        for (soundbar in listOf(null, Soundbar.SHOWS_ITS_NUMBER)) for (presses in listOf(-2, -1, 1, 3)) for (quietS in listOf(5.0, 28.0, 40.0, 300.0)) {
            val tv = FakeTv(if (soundbar == null) known else knownSoundbar, chosenStep = 8)
            if (soundbar != null) tv.connect(soundbar)
            tv.play(speechDb, 60.0)
            val (before) = tv.heard()
            tv.play(speechDb + 12, 20.0)
            tv.play(speechDb - 8, 4.0)
            tv.press(presses)
            tv.play(speechDb - 8, quietS)
            tv.play(speechDb, 5.0)
            // Turning up only makes up for what was turned down. A loud scene is remembered for longer, by 1 dB after 20 s.
            assertEquals(before + minOf(0, 2 * presses), tv.heard()[0], 1.3, "soundbar: $soundbar, $presses presses, then $quietS s of quiet voices")
        }
    }

    /** Nobody hears any voices then, so that says nothing about how loud they should be. */
    @Test
    fun `whoever turns the TV up right after a film has stopped finds that number later`() {
        val tv = tv()
        tv.play(null, 0.4)
        tv.turnUp()
        tv.run(20.0)
        assertEquals(12, tv.step)
        assertEquals(emptyMap(), tv.saved.held)
    }

    /** Then the volume makes up for nothing, and what is held has to stay as it is. */
    @Test
    fun `whoever turns up a film that goes past the guard does not find it quieter after a pause`() {
        val tv = tv()
        tv.bypasses = true
        tv.run(35.0)
        assertTrue(tv.step < 8, "turned down as there is no protection: ${tv.step}")
        while (tv.step < 8) {
            tv.pressUp()
            tv.run(0.4)
        }
        tv.run(20.0)
        tv.play(null, 20.0)
        assertEquals(8, tv.step)
        assertEquals(emptyMap(), tv.saved.held)
    }

    /** An evening after somebody has turned up something that lacked 4 dB. */
    private val setBefore = GuardMemory(gains = mapOf("film" to -4.0), setByEar = setOf("film"))

    /** What else can happen before somebody goes back to the old number. */
    private val alsoHappens = listOf(
        "nothing", "a try", "a pause", "a mute", "a break", "a choice", "a new choice", "a lower number", "a quiet scene", "a quick hand",
        "a stop on the way", "a quick stop", "a step too far",
        "a choice after a loud scene", "a choice after a loud scene and a stop", "a choice after a loud scene and normal voices",
        "a choice after a loud scene and a break at the lower number",
    )

    /** After a loud scene or a phone call, many people just go back to the number they know. */
    @Test
    fun `whoever goes back to the old number hears what they heard there before`() {
        for (soundbar in listOf(null, Soundbar.GETS_A_KEY, Soundbar.SHOWS_ITS_NUMBER)) for (memory in listOf(GuardMemory(), setBefore)) for (quietDb in listOf(-3.0, -7.0, -10.0)) for (seconds in listOf(5.0, 600.0)) for (also in alsoHappens) {
            // The louder the scene was, the longer it takes until the voices are back.
            val loudDb = if (also == "a quick stop") 20 else 12
            fun evening(steps: Int) = FakeTv(memory.copy(outputs = (if (soundbar == null) known else knownSoundbar).outputs), chosenStep = 10).apply {
                if (soundbar != null) connect(soundbar)
                play(speechDb + quietDb, 60.0)
                if ("after a loud scene" in also) {
                    play(speechDb + loudDb, 20.0)
                    play(speechDb + quietDb, 3.0)
                    press(2)
                }
                if (also == "a try" || also == "a choice" || also == "a quick hand") press(2)
                if (also == "a lower number" || also == "a step too far") press(-2)
                run(if (also == "a try") 3.0 else 20.0)
                if (also == "a try") press(-2)
                run(20.0)
                play(speechDb + loudDb, 20.0)
                if (also == "a pause") play(null, 2.0)
                if (also == "a quiet scene") play(speechDb + quietDb, 3.0)
                // Before the voices are back at where they belong.
                if (also == "a quick hand") play(speechDb + quietDb, 0.5)
                // From now on, the same number means something else.
                if (also == "a new choice") {
                    play(speechDb + quietDb, 3.0)
                    press(2)
                    run(20.0)
                    press(-2)
                    run(20.0)
                }
                press(-steps)
                run(seconds)
                if ("normal voices" in also) play(speechDb, 10.0)
                if ("lower number" in also && "break" in also) play(null, 3.0)
                if (also == "a mute") repeat(2) {
                    pressMute()
                    run(5.0)
                }
                play(speechDb + quietDb, if (also == "a quick stop") 1.3 else 5.0)
                for (i in 1..4) {
                    if (steps == 0) {
                        run(0.3)
                    } else {
                        soundDb = if (also == "a break" && i == 2) null else speechDb + quietDb
                        press(1)
                    }
                    if ("stop" in also && i == 2) run(20.0)
                }
                if (also == "a step too far" && steps > 0) {
                    press(1)
                    press(-1)
                }
                run(2.0)
            }
            val name = "soundbar: $soundbar, ${memory.gains}, voices at $quietDb dB, turned down for $seconds s, also $also"
            val tv = evening(4)
            val expected = evening(0)
            assertEquals(expected.heard()[0], tv.heard()[0], 1.0, "$name: voices right after that")
            for (each in listOf(tv, expected)) each.run(300.0)
            for ((now, before) in tv.heard() zip expected.heard()) assertEquals(before, now, 0.3, "$name: voices and a scream")
            for (each in listOf(tv, expected)) {
                each.play(speechDb + 12, 20.0)
                each.play(speechDb + quietDb, 5.0)
            }
            for ((now, before) in tv.heard() zip expected.heard()) assertEquals(before, now, 0.3, "$name: after the next loud scene")
            for (each in listOf(tv, expected)) each.play(null, 3.0)
            assertEquals(expected.step, tv.step, name)
            assertEquals(expected.saved.setByEar, tv.saved.setByEar, "$name: on later evenings")
        }
    }

    /** They come from a higher number that was too loud for them. So this one is no way back, but what they want to hear now. */
    @Test
    fun `whoever comes down to the old number because it is too loud does not find it louder again later`() {
        for (soundbar in listOf(null, Soundbar.GETS_A_KEY, Soundbar.SHOWS_ITS_NUMBER)) {
            val tv = tv(if (soundbar == null) known else knownSoundbar) { if (soundbar != null) connect(soundbar) }
            tv.play(speechDb - 7, 5.0)
            tv.press(4)
            tv.run(60.0)
            tv.press(-4)
            tv.run(2.0)
            val (voices) = tv.heard()
            tv.run(300.0)
            assertEquals(voices, tv.heard()[0], 0.3, "soundbar: $soundbar")
        }
    }

    /** Then nobody has chosen anything, although the TV has only been at that number for a moment. */
    @Test
    fun `whoever tries a key after a loud scene and takes it back has changed nothing`() {
        for (soundbar in listOf(null, Soundbar.GETS_A_KEY, Soundbar.SHOWS_ITS_NUMBER)) for (memory in listOf(GuardMemory(), setBefore)) for (seconds in listOf(0.5, 1.3, 2.0)) {
            fun evening(tries: Boolean) = FakeTv(memory.copy(outputs = (if (soundbar == null) known else knownSoundbar).outputs), chosenStep = 10).apply {
                if (soundbar != null) connect(soundbar)
                play(speechDb - 10, 60.0)
                play(speechDb + 20, 20.0)
                press(-2)
                play(speechDb - 10, seconds)
                if (tries) for (steps in listOf(1, -1)) press(steps)
                run(300.0)
            }
            assertEquals(evening(false).heard()[0], evening(true).heard()[0], 0.3, "soundbar: $soundbar, ${memory.gains}, $seconds s after the scene")
        }
    }

    /** It was there when the app came into use, so somebody knows that number. */
    @Test
    fun `whoever turns a video down right at its start and goes back to the old number hears what they heard there before`() {
        for (soundbar in listOf(null, Soundbar.GETS_A_KEY, Soundbar.SHOWS_ITS_NUMBER)) {
            fun evening(steps: Int) = FakeTv(if (soundbar == null) known else knownSoundbar, chosenStep = 10).apply {
                if (soundbar != null) connect(soundbar)
                play(speechDb, 60.0)
                app = "channel"
                play(speechDb + 12, 5.0)
                press(-steps)
                run(20.0)
                play(speechDb - 10, 5.0)
                press(steps)
                run(300.0)
            }
            assertEquals(evening(0).heard()[0], evening(4).heard()[0], 0.3, "soundbar: $soundbar")
        }
    }

    /** Then the old number says nothing any more. */
    @Test
    fun `whoever has got used to a lower number only turns up the voices, even if they stop at the old one`() {
        val tv = tv()
        tv.play(speechDb + 12, 20.0)
        repeat(4) {
            tv.pressDown()
            tv.run(0.3)
        }
        tv.run(1_200.0)
        tv.play(speechDb, 5.0)
        val (voices, scream) = tv.heard()
        repeat(4) {
            tv.pressUp()
            tv.run(0.3)
        }
        tv.run(1.0)
        assertSame(listOf(voices + 8, scream), tv, "the old number")
    }

    /** Anywhere else, they have stopped by ear. Then every key press counts, and nothing gets louder than what plays. */
    @Test
    fun `whoever stops short of the old number or goes past it finds only the voices louder`() {
        val tv = tv()
        tv.play(speechDb + 12, 20.0)
        tv.press(-4)
        tv.play(speechDb, 5.0)
        val (voices, scream) = tv.heard()
        // Only where they are now matters, however they got there.
        for (step in listOf(5, 6, 7, 8, 9, 10, 11, 8, 6, 9, 5, 10, 8, 7, 9)) {
            while (tv.step != step) tv.press(if (tv.step < step) 1 else -1)
            tv.run(1.0)
            val louderDb = 2.0 * (step - 4)
            // The gain was at -10 dB. Beyond that, there is nothing to make up for.
            val louderScreamDb = if (step == 8) louderDb else maxOf(0.0, louderDb - 10)
            assertSame(listOf(voices + louderDb, scream + louderScreamDb), tv, "step $step")
        }
        tv.play(null, 5.0)
        assertEquals(4, tv.step)
    }

    /** Whoever goes on from a number that they know has not gone back to it. */
    @Test
    fun `a number that somebody only passes makes no difference`() {
        fun evening(change: FakeTv.() -> Unit) = tv().apply {
            play(speechDb + 4, 60.0)
            press(-1)
            run(60.0)
            change()
            run(2.0)
        }
        assertSame(evening { choose(9) }.heard(), evening { press(2) }, "past number 8")
    }

    /** They may have done that for an advertisement or a phone call. If the volume went back, all would be louder at the old number than before. */
    @Test
    fun `a pause does not change the number while somebody has turned the TV down for now`() {
        val tv = tv().turnUp()
        tv.run(20.0)
        tv.press(-6)
        for ((seconds, step) in listOf(15.0 to 6, 600.0 to 6, 400.0 to 2)) {
            tv.play(speechDb, seconds)
            val before = tv.heard()
            tv.play(null, 3.0)
            assertEquals(step, tv.step, "after $seconds s")
            tv.play(speechDb, 5.0)
            assertSame(before, tv, "after $seconds s")
        }
    }

    /** They still see it on the screen, and would wonder where it goes. */
    @Test
    fun `the volume does not go back while somebody looks at the number`() {
        val tv = tv().turnUp()
        tv.run(20.0)
        tv.play(null, 0.5)
        for ((steps, step) in listOf(-1 to 11, 1 to 12, 1 to 13, -1 to 12)) {
            tv.press(steps)
            tv.run(3.0)
            assertEquals(step, tv.step)
        }
        tv.run(3.0)
        assertEquals(8, tv.step)
    }

    /** During the check nothing is held, and the film may go on before it is over. There will be a better moment. */
    @Test
    fun `an output that is known is not checked while the volume makes up for something`() {
        fun FakeTv.isCheckedAfter(steps: Int): Boolean {
            play(speechDb, 5.0)
            press(steps)
            run(5.0)
            soundDb = null
            var isChecked = false
            run(60.0) {
                if (toneDb != null) isChecked = true
            }
            return isChecked
        }
        val tv = tv().turnUp()
        tv.run(20.0)
        for ((steps, step) in listOf(-6 to 6, 6 to 8)) {
            assertEquals(step == 8, tv.isCheckedAfter(steps), "at step $step")
            assertEquals(step, tv.step)
        }
        // On a soundbar nothing is held, so nothing has to wait.
        val bar = tv(knownSoundbar) { connect(Soundbar.SHOWS_ITS_NUMBER) }.turnUp()
        bar.run(20.0)
        assertTrue(bar.isCheckedAfter(-6))
    }

    /** To some of them, each new number is one key press. So nothing can go back there, and nothing is held. */
    @Test
    fun `on a soundbar, whoever turns the next loud video down once has everything as they want it from then on`() {
        for (soundbar in Soundbar.entries) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            val (voices, scream) = tv.heard()
            val loud = tv.roomDb(speechDb + 12)
            tv.turnUp()
            tv.play(null, 3.0)
            tv.play(speechDb + 12, 5.0)
            // To the guard, it was turned up for quiet voices. So it does what it can.
            assertTrue(tv.roomDb(speechDb + 12) in loud + 1.5..loud + 8.5, "$soundbar: it is louder, by no more than that")
            tv.press(-4)
            assertTrue(tv.roomDb(speechDb + 12) in loud - 6.5..loud + 0.5, "$soundbar: as loud as before, or quieter until there are voices again")
            repeat(3) {
                if (it > 0) assertEquals(loud, tv.roomDb(speechDb + 12), 0.5, "$soundbar: a loud video")
                tv.play(null, 30.0)
                tv.play(speechDb, 5.0)
                assertSame(listOf(voices + 8, scream), tv, "$soundbar")
                tv.play(speechDb + 12, 20.0)
            }
            assertTrue(tv.saved.held.isEmpty() && tv.timesSet == 0, "$soundbar")
            assertEquals(8, tv.soundbarStep, "$soundbar")
        }
    }

    /** Otherwise, all that goes past the guard would get louder and louder, until nobody can turn the TV up any further. */
    @Test
    fun `on a soundbar, the volume does not climb from one evening to the next`() {
        for (soundbar in Soundbar.entries) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            val (voices) = tv.heard()
            val loud = tv.roomDb(speechDb + 12)
            val steps = List(15) {
                tv.app = listOf("film", "news", "clips")[it % 3]
                tv.play(speechDb + 12, 200.0)
                while (tv.roomDb(speechDb + 12) > loud + 3) {
                    tv.pressDown()
                    tv.run(0.5)
                }
                tv.play(speechDb, 4.0)
                while (tv.roomDb(speechDb) < voices + 5) {
                    tv.pressUp()
                    tv.run(0.5)
                }
                tv.play(null, 10.0)
                tv.restartGuard()
                tv.soundbarStep
            }
            assertTrue(steps.max() <= 11, "$soundbar: $steps")
            assertTrue(steps.takeLast(6).max() <= steps.take(3).max(), "$soundbar: $steps")
        }
    }

    /** The volume still makes up for what the guard turns down there. If it forgets that, words get louder and louder by themselves. */
    @Test
    fun `on a soundbar, everything stays as somebody has set it, whatever happens before they come back to the app`() {
        val events = mapOf<String, (FakeTv) -> Unit>(
            "a look at the home screen" to { tv ->
                tv.app = "home"
                tv.play(speechDb + 4, 3.0)
                tv.app = "film"
            },
            "the same on a muted TV" to { tv ->
                tv.pressMute()
                tv.app = "home"
                tv.play(speechDb + 4, 3.0)
                tv.app = "film"
                tv.run(3.0)
                tv.pressMute()
            },
            "an app that goes past the guard" to { tv ->
                tv.app = "news"
                tv.bypasses = true
                tv.play(speechDb, 10.0)
                tv.bypasses = false
                tv.app = "film"
            },
            "a guard that starts again" to { it.restartGuard() },
            "some time with headphones at a lower volume" to { tv ->
                val soundbar = tv.soundbar
                tv.soundbar = null
                tv.output = "Bluetooth"
                tv.choose(3)
                tv.play(speechDb, 30.0)
                // Android can still show the step of the headphones when their name is gone.
                tv.volumeLateMs = 100
                tv.output = "HDMI"
                tv.soundbar = soundbar
            },
            "a night" to { tv ->
                tv.awake = false
                tv.run(3_600.0)
                tv.restartGuard()
                tv.awake = true
            },
            "a lower number that nobody has heard" to { tv ->
                tv.app = "home"
                tv.press(-3)
                tv.run(10.0)
                tv.app = "film"
                tv.run(10.0)
                tv.press(3)
            },
            "a lower number for the night" to { tv ->
                tv.press(-3)
                tv.awake = false
                tv.run(3_600.0)
                tv.restartGuard()
                tv.awake = true
                tv.run(10.0)
                tv.press(3)
            },
            "a while without protection" to { tv ->
                tv.settings = Settings(Protection(enabled = false))
                tv.play(speechDb, 20.0)
                tv.press(1)
                tv.press(-1)
                tv.play(null, 5.0)
                tv.settings = Settings()
            },
            "a lower number for another app" to { tv ->
                tv.app = "clips"
                tv.play(speechDb + 6, 60.0)
                tv.press(-3)
                tv.run(60.0)
                tv.press(3)
                tv.run(5.0)
                tv.app = "film"
            },
            "a lower number while the guard is gone" to { tv ->
                tv.restartGuard {
                    repeat(3) { tv.pressDown() }
                    emptyMap()
                }
                tv.run(10.0)
                tv.press(3)
            },
        )
        for (soundbar in Soundbar.entries) for ((name, happens) in events) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            val loud = tv.roomDb(speechDb + 12)
            tv.turnUp()
            // Within seconds, a scream is held down further, because these voices are quiet. A guard that starts again has to find that out anew.
            val (_, scream) = tv.heard()
            tv.run(5.0)
            val before = listOf(tv.heard()[0], scream)
            tv.play(null, 5.0)
            happens(tv)
            tv.play(null, 30.0)
            tv.play(speechDb, 120.0)
            assertEquals(before[0], tv.heard()[0], 0.3, "$soundbar after $name: voices")
            assertNoLouder(before, tv, "$soundbar after $name")

            // What is loud is louder by what the volume makes up for, but only until somebody turns it down. To the guard, these
            // voices are quiet, so it holds that down by up to 6 dB more.
            tv.play(speechDb + 12, 10.0)
            assertTrue(tv.roomDb(speechDb + 12) - loud in 1.5..8.5, "$soundbar after $name: a loud video at ${tv.roomDb(speechDb + 12)} instead of $loud dB")
            repeat(4) {
                tv.pressDown()
                tv.run(0.3)
            }
            tv.run(1.0)
            assertTrue(tv.roomDb(speechDb + 12) - loud in -6.5..0.5, "$soundbar after $name: a loud video that was turned down, at ${tv.roomDb(speechDb + 12)} instead of $loud dB")
            // The guard may be gone at any moment, and what it knows then has to fit together.
            tv.restartGuard()
            tv.play(null, 30.0)
            tv.play(speechDb, 5.0)
            assertEquals(before[0], tv.heard()[0], 0.3, "$soundbar after $name: voices after that")
        }
    }

    /** On an earlier evening, somebody has set the voices by ear with the higher number. Nobody hears any difference before something plays. */
    @Test
    fun `on a soundbar, whoever looks at a higher number while nothing plays and goes back hears what they heard there before`() {
        for (soundbar in Soundbar.entries) for (seconds in listOf(1.0, 60.0)) {
            val memory = knownSoundbar.copy(madeUp = mapOf("film@HDMI" to HeldVolume(12, -8.0)))
            val tv = FakeTv(memory, chosenStep = 8).apply { connect(soundbar) }
            tv.play(speechDb, 60.0)
            val before = tv.heard()
            tv.play(null, 5.0)
            tv.press(4)
            tv.run(seconds)
            tv.press(-4)
            tv.play(speechDb, 5.0)
            assertSame(before, tv, "$soundbar, $seconds s")
        }
    }

    /** A setting of the TV can be enough for that. The number is the same as before, and nobody has touched it. */
    @Test
    fun `on a soundbar, voices stay as somebody has set them when Android turns the sound down from now on`() {
        for (soundbar in Soundbar.entries) {
            val memory = knownSoundbar.copy(gains = mapOf("film" to -8.0), madeUp = mapOf("film@HDMI" to HeldVolume(12, -8.0)))
            val tv = FakeTv(memory, chosenStep = 12).apply { connect(soundbar) }
            tv.volumePlace = VolumePlace.BEFORE_EFFECT
            tv.play(speechDb, 60.0)
            val (voices) = tv.heard()
            tv.play(null, 40.0)
            assertEquals(VolumePlace.BEFORE_EFFECT, tv.saved.outputs.getValue("HDMI").volumePlace, "$soundbar")
            tv.restartGuard()
            tv.play(null, 40.0)
            tv.play(speechDb, 60.0)
            assertEquals(voices, tv.heard()[0], 0.3, "$soundbar")
        }
    }

    /** There, the app finds out that the film needs no turning down any more. But with the old number, the volume still makes up for that. */
    @Test
    fun `on a soundbar, a film is as loud as before after a long time with headphones or a lower number`() {
        val events = mapOf<String, (FakeTv) -> Unit>(
            "headphones" to { tv ->
                val soundbar = tv.soundbar
                tv.soundbar = null
                tv.output = "Bluetooth"
                tv.choose(8)
                // As long as nobody knows who sets their volume, the gain stays as it is.
                tv.play(null, 30.0)
                tv.play(speechDb, 600.0)
                tv.output = "HDMI"
                tv.soundbar = soundbar
            },
            "a lower number" to { tv ->
                tv.play(null, 5.0)
                tv.press(-4)
                tv.restartGuard()
                tv.play(null, 30.0)
                tv.play(speechDb, 600.0)
                tv.play(null, 5.0)
                tv.press(4)
            },
        )
        for (soundbar in Soundbar.entries) for ((name, happens) in events) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            tv.turnUp()
            // Whoever goes back sooner has only tried it.
            tv.run(15.0)
            val (voices) = tv.heard()
            happens(tv)
            tv.play(null, 30.0)
            tv.play(speechDb, 120.0)
            assertEquals(voices, tv.heard()[0], 0.3, "$soundbar after $name")
        }
    }

    /** The volume of a soundbar makes up for the gain of an app, but only there. Everywhere else, the app needs that gain itself. */
    @Test
    fun `after an evening with a soundbar, everything else is as loud as somebody has set it there`() {
        for (soundbar in Soundbar.entries) for (other in listOf("Bluetooth", "Speaker")) for (steps in 3..5) for (more in -1..1) {
            val memory = GuardMemory(outputs = knownSoundbar.outputs + (other to OutputTraits(heard = true)))
            val tv = FakeTv(memory, chosenStep = 8).apply { connect(soundbar) }
            fun setByEar(steps: Int): Double {
                tv.press(steps)
                tv.run(60.0)
                return tv.heard()[0]
            }
            tv.play(null, 45.0)
            tv.play(speechDb + 12, 300.0)
            tv.play(speechDb, 4.0)
            val turnedDownDb = tv.status.gainDb
            val here = setByEar(steps)
            tv.listenOn(other, soundbar)
            tv.play(speechDb, 10.0)
            val name = "$other after an evening with $soundbar, $steps steps there and $more here"
            assertEquals(speechDb + tv.dbOfStep(8) + turnedDownDb + 2 * steps, tv.heard()[0], 0.3, name)
            val there = setByEar(more)
            for (evening in 1..2) {
                tv.listenOn("HDMI", soundbar)
                tv.play(speechDb, 10.0)
                assertEquals(here, tv.heard()[0], 0.3, "$soundbar, then $name, evening $evening")
                tv.listenOn(other, soundbar)
                tv.play(speechDb, 10.0)
                assertEquals(there, tv.heard()[0], 0.3, "$name, evening $evening")
                tv.run(300.0)
                assertEquals(there, tv.heard()[0], 0.3, "$name, evening $evening, later")
            }
        }
    }

    /** Whether they have pressed the keys for voices or for something loud, and have ever set the film by ear anywhere else or not. */
    @Test
    fun `whatever somebody does on a soundbar, everything else is as loud as before`() {
        val evenings = mapOf<String, (FakeTv) -> Unit>(
            "voices turned up" to {
                it.play(speechDb, 30.0)
                it.press(2)
            },
            "a loud scene turned down" to {
                it.play(speechDb, 30.0)
                it.play(speechDb + 14, 6.0)
                it.press(-2)
                it.run(20.0)
            },
            "voices turned up after a loud show" to {
                it.play(speechDb + 12, 300.0)
                it.play(speechDb, 5.0)
                it.press(4)
            },
            "voices turned up after a loud show, and then down a little" to {
                it.play(speechDb + 12, 300.0)
                it.play(speechDb, 5.0)
                it.press(4)
                it.run(20.0)
                it.press(-1)
                it.run(20.0)
            },
            "both" to {
                it.play(speechDb + 12, 300.0)
                it.play(speechDb, 5.0)
                it.press(4)
                it.run(20.0)
                it.play(speechDb + 14, 6.0)
                it.press(-3)
                it.run(20.0)
            },
        )
        for (soundbar in Soundbar.entries) for (other in listOf("Bluetooth", "Speaker")) for (steps in listOf(0, 3)) for ((name, evening) in evenings) {
            val tv = FakeTv(GuardMemory(outputs = knownSoundbar.outputs + (other to OutputTraits(heard = true))), chosenStep = 8)
            tv.listenOn(other, soundbar)
            if (steps > 0) {
                tv.play(speechDb + 12, 300.0)
                tv.play(speechDb, 4.0)
                tv.press(steps)
            }
            tv.play(speechDb, 60.0)
            tv.play(null, 10.0)
            tv.play(speechDb, 10.0)
            val before = tv.heard()
            tv.listenOn("HDMI", soundbar)
            evening(tv)
            tv.play(speechDb, 60.0)
            tv.listenOn(other, soundbar)
            for (seconds in listOf(10.0, 600.0)) {
                tv.play(speechDb, seconds)
                val what = "$other with $steps steps up there, $name on $soundbar, $seconds s"
                // Whatever is that close to normal speech stays as it is, unless somebody has set it by ear.
                assertTrue(tv.heard()[0] > before[0] - (if (steps == 0) 2.1 else 0.3), "$what: ${tv.heard()} instead of $before")
                // The limits follow the voices, and that takes minutes.
                if (seconds > 60) assertNoLouder(before, tv, what)
            }
        }
    }

    /** They have only wondered what that would be like, and have gone back to what they had set before. */
    @Test
    fun `whoever tries a higher number for a few seconds finds everything as before, also on the next evening`() {
        for (seconds in listOf(1.0, 5.0, 9.0)) {
            val tv = tv()
            tv.press(2)
            tv.run(60.0)
            fun nextEvening() = with(tv) {
                play(null, 10.0)
                restartGuard()
                play(null, 30.0)
                play(speechDb, 30.0)
                assertEquals(8, step)
                heard()
            }
            val before = nextEvening()
            tv.press(3)
            tv.run(seconds)
            assertEquals(before[0] + 6, tv.heard()[0], 0.3, "tried for $seconds s")
            tv.press(-3)
            tv.run(60.0)
            assertEquals(before[0], tv.heard()[0], 0.3, "tried for $seconds s and taken back")
            assertNoLouder(before, tv, "tried for $seconds s and taken back")
            val after = nextEvening()
            assertEquals(before[0], after[0], 0.3, "tried for $seconds s, on the next evening")
            assertNoLouder(before, tv, "tried for $seconds s, on the next evening")
        }
    }

    /** Whatever the app finds out about the film in the meantime, that number is the one at which they have set it. */
    @Test
    fun `on a soundbar, a film is as loud as somebody has set it whenever the TV is back at that number`() {
        val events = mapOf<String, (FakeTv) -> Unit>(
            "voices" to { it.play(speechDb, 400.0) },
            "something loud" to { it.play(speechDb + 12, 600.0) },
        )
        for (soundbar in Soundbar.entries) for (steps in listOf(1, 2, 4)) for (loudS in listOf(60.0, 600.0)) for ((name, happens) in events) {
            val tv = FakeTv(knownSoundbar, chosenStep = 10).apply { connect(soundbar) }
            tv.play(speechDb + 12, loudS)
            tv.play(speechDb, 5.0)
            tv.press(steps)
            tv.run(60.0)
            val (voices) = tv.heard()
            fun turn(steps: Int) {
                tv.play(null, 5.0)
                tv.app = "news"
                tv.play(speechDb, 10.0)
                tv.press(steps)
                tv.run(60.0)
                tv.play(null, 5.0)
                tv.app = "film"
            }
            turn(-2)
            happens(tv)
            turn(2)
            tv.play(speechDb, 10.0)
            assertEquals(voices, tv.heard()[0], 0.3, "$soundbar, $steps steps after $loudS s, then $name")
            tv.run(300.0)
            assertEquals(voices, tv.heard()[0], 0.3, "$soundbar, $steps steps after $loudS s, then $name, later")
        }
    }

    /** At most 12 dB can be held. The volume makes up for the rest, and it still does when it has gone back by itself. */
    @Test
    fun `whoever turns a loud video down that is louder than before a pause has the voices after it as before`() {
        val tv = FakeTv(known, chosenStep = 8)
        tv.play(speechDb + 22, 600.0)
        tv.play(speechDb, 4.0)
        tv.press(8)
        tv.run(5.0)
        val (voices) = tv.heard()
        tv.play(null, 3.0)
        assertEquals(10, tv.step)
        tv.play(speechDb, 60.0)
        assertEquals(voices, tv.heard()[0], 0.3)
        tv.play(speechDb + 22, 10.0)
        tv.press(-2)
        tv.play(speechDb, 20.0)
        assertEquals(voices, tv.heard()[0], 0.3)
    }

    /** Then the volume makes up for as much as before, and it is no accident that they are back at that number. */
    @Test
    fun `on a soundbar that was turned down for another app, whoever turns it back up hears what they had set`() {
        for (soundbar in Soundbar.entries) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            tv.turnUp()
            tv.run(5.0)
            val before = tv.heard()
            tv.play(null, 5.0)
            tv.app = "news"
            tv.play(speechDb, 5.0)
            repeat(4) {
                tv.pressDown()
                tv.run(0.3)
            }
            tv.run(20.0)
            tv.play(null, 5.0)
            tv.app = "film"
            tv.play(speechDb, 5.0)
            tv.turnUp()
            tv.run(120.0)
            assertEquals(before[0], tv.heard()[0], 0.3, "$soundbar: voices")
            assertNoLouder(before, tv, "$soundbar")
        }
    }

    /** They know the number of the call as well. But now they have not gone back to it, only away from what is too loud. */
    @Test
    fun `on a soundbar, whoever turns a loud video down right after a phone call has the voices after it as before`() {
        for (soundbar in Soundbar.entries) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            tv.turnUp()
            tv.run(20.0)
            val (voices) = tv.heard()
            tv.press(-4)
            tv.run(60.0)
            tv.press(4)
            tv.run(3.0)
            tv.play(speechDb + 12, 4.0)
            tv.press(-4)
            tv.run(10.0)
            tv.play(speechDb, 5.0)
            assertEquals(voices, tv.heard()[0], 0.3, "$soundbar")
        }
    }

    /** The voices were too quiet at that number when they turned them up. They have not forgotten that, so nor has the app. */
    @Test
    fun `on a soundbar, whoever has turned a loud video down has the voices as set at the number where they were too quiet`() {
        for (soundbar in Soundbar.entries) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            tv.turnUp()
            tv.run(20.0)
            val (voices) = tv.heard()
            tv.play(speechDb + 12, 4.0)
            tv.press(-6)
            tv.run(10.0)
            tv.play(speechDb, 5.0)
            tv.press(2)
            assertEquals(voices, tv.heard()[0], 0.3, "$soundbar")
        }
    }

    /** They have also told what they think of the number from before the call, although it is higher. */
    @Test
    fun `on a soundbar, whoever has turned a loud video down gets no quieter voices at a number where they were too quiet`() {
        for (soundbar in Soundbar.entries) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            tv.press(-3)
            tv.run(15.0)
            tv.press(2)
            tv.run(15.0)
            tv.play(speechDb + 12, 4.0)
            tv.press(-2)
            tv.run(10.0)
            tv.play(speechDb, 5.0)
            val (voices) = tv.heard()
            tv.press(3)
            tv.run(2.0)
            assertEquals(8, tv.step)
            assertEquals(voices + 6, tv.heard()[0], 0.3, "$soundbar")
        }
    }

    /** They may have meant only the call. So the old number means what it did, also when nothing plays while they go back to it. */
    @Test
    fun `on a soundbar, whoever turns a loud video down for a while and goes back to the old number has everything as before`() {
        for (soundbar in Soundbar.entries) for (isHeard in listOf(true, false)) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            tv.turnUp()
            tv.run(15.0)
            val before = tv.heard()
            val name = "$soundbar, heard: $isHeard"
            tv.play(speechDb + 12, 10.0)
            tv.press(-4)
            tv.run(60.0)
            if (!isHeard) tv.play(null, 3.0)
            tv.press(4)
            tv.play(speechDb, 120.0)
            assertEquals(before[0], tv.heard()[0], 0.3, "$name: voices")
            assertNoLouder(before, tv, name)
            // The next time, it is the video that they find too loud.
            tv.play(speechDb + 12, 10.0)
            tv.press(-4)
            tv.play(null, 30.0)
            tv.play(speechDb, 5.0)
            assertEquals(before[0], tv.heard()[0], 0.3, "$name: voices after that")
        }
    }

    /** What the guard still finds quiet can be too loud for somebody who has turned the TV up. That must not add up. */
    @Test
    fun `on a soundbar, the volume never makes up for more than what was turned down`() {
        for (soundbar in Soundbar.entries) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            tv.turnUp()
            val (voices) = tv.heard()
            repeat(4) {
                tv.play(speechDb + 6, 20.0)
                tv.press(-3)
                tv.run(5.0)
                tv.restartGuard()
                tv.play(speechDb, 20.0)
                tv.press(3)
                tv.run(5.0)
                assertEquals(voices, tv.heard()[0], 0.3, "$soundbar")
            }
            tv.app = "home"
            tv.play(null, 5.0)
            tv.press(-2)
            tv.run(5.0)
            tv.app = "film"
            tv.play(speechDb, 60.0)
            assertEquals(voices, tv.heard()[0], 0.3, "$soundbar, with a lower number")
        }
    }

    /** The volume makes up for as much less. */
    @Test
    fun `on a soundbar that was turned down in the meantime, a loud video has to be turned down by the rest only`() {
        val tv = tv(knownSoundbar) { connect(Soundbar.SHOWS_ITS_NUMBER) }
        val loud = tv.roomDb(speechDb + 12)
        tv.turnUp()
        tv.run(5.0)
        val (voices) = tv.heard()
        tv.play(null, 5.0)
        tv.app = "home"
        repeat(2) {
            tv.pressDown()
            tv.run(0.5)
        }
        tv.run(10.0)
        tv.app = "film"
        tv.play(speechDb, 120.0)
        assertEquals(voices, tv.heard()[0], 0.3)
        tv.play(speechDb + 12, 10.0)
        // To the guard, these voices are quiet, so it holds what is loud down by up to 6 dB more.
        assertTrue(tv.roomDb(speechDb + 12) - loud in -2.5..4.5, "a loud video at ${tv.roomDb(speechDb + 12)} instead of $loud dB")
        repeat(4) {
            tv.pressDown()
            tv.run(0.3)
        }
        // Two of the four presses were about what the volume still made up for. After the others, all of it is quieter.
        tv.run(10.0)
        assertTrue(tv.roomDb(speechDb + 12) - loud in -10.5..-3.5, "a loud video at ${tv.roomDb(speechDb + 12)} instead of $loud dB")
        tv.play(speechDb, 5.0)
        assertEquals(voices - 4, tv.heard()[0], 0.3)
    }

    /**
     * The gain is still low then, so they need a number that is too high for everything else. When they are back at the usual one,
     * the volume no longer makes up for that gain, and nothing else would ever bring it back.
     */
    @Test
    fun `on a soundbar, a video that was turned up right after something loud is not too quiet at the usual number from then on`() {
        val events = mapOf<String, (FakeTv) -> Unit>(
            "with another app" to { tv ->
                tv.app = "news"
                tv.play(speechDb, 10.0)
                tv.press(-6)
                tv.run(20.0)
                tv.play(null, 2.0)
                tv.app = "clips"
            },
            "between two videos" to { tv ->
                tv.play(null, 2.0)
                tv.press(-6)
            },
            "on the next evening, before anything plays" to { tv ->
                tv.play(null, 2.0)
                tv.awake = false
                tv.run(3_600.0)
                tv.restartGuard()
                tv.awake = true
                repeat(6) {
                    tv.press(-1)
                    tv.run(5.0)
                }
            },
        )
        for (soundbar in Soundbar.entries) for ((name, happens) in events) {
            val tv = FakeTv(knownSoundbar, chosenStep = 8).apply { connect(soundbar) }
            tv.app = "clips"
            tv.play(null, 45.0)
            tv.play(speechDb, 60.0)
            val usual = tv.heard() + tv.roomDb(speechDb - 9)
            tv.play(speechDb + 13, 40.0)
            tv.play(speechDb - 9, 5.0)
            tv.press(6)
            tv.run(20.0)
            happens(tv)
            tv.play(null, 5.0)
            tv.play(speechDb - 9, 10.0)
            assertEquals(usual[2], tv.roomDb(speechDb - 9), 0.3, "$soundbar, $name: quiet voices")
            // After quiet voices, it takes the guard some minutes to expect normal ones again.
            tv.play(speechDb, 200.0)
            assertSame(usual.take(2), tv, "$soundbar, $name")
            // From there, each key does what it says.
            tv.press(2)
            tv.run(2.0)
            assertEquals(usual[0] + 4, tv.heard()[0], 0.3, "$soundbar, $name: turned up")
        }
    }

    /** Nobody hears then what the keys do to the gain. And some soundbars have only been turned down in the eyes of Android, so the next key takes that back. */
    @Test
    fun `on a soundbar, keys pressed while sound goes past the guard change nothing about what was set by ear`() {
        for (soundbar in Soundbar.entries) for (byDb in listOf(6.0, 2.0)) for (keys in listOf(listOf(-1, 1), listOf(1, -1), listOf(-1, -1), listOf(-1, -1, -1))) {
            // After more than one step, nobody knows the number of a soundbar that says nothing.
            if (soundbar == Soundbar.GETS_A_KEY_AND_SAYS_NOTHING && byDb > 2) continue
            val tv = tv(knownSoundbar) {
                connect(soundbar)
                settings = Settings(Protection(lowerUnprotectedDb = byDb))
            }.turnUp()
            tv.run(20.0)
            val before = listOf(12, 10).associateWith { tv.heardAt(it) }
            tv.bypasses = true
            tv.play(speechDb, 60.0)
            for (key in keys) tv.press(key)
            tv.play(null, 5.0)
            tv.bypasses = false
            for ((step, heard) in before.toSortedMap()) {
                tv.heardAt(step)
                assertSame(heard, tv, "$soundbar at step $step after the keys $keys, turned down by $byDb dB")
            }
        }
    }

    /**
     * It goes down by one step, however far the guard wants it to, and Android shows the number that the guard has set. So once
     * somebody goes on from there, nobody knows any more what the numbers from before mean.
     */
    @Test
    fun `a soundbar that says nothing gets no louder by itself after keys for sound that goes past the guard`() {
        val elsewhere = "clips@TV speakers" to HeldVolume(9, -4.0, -6.0)
        // One that has changed before starts out like a new one each evening, until the first silence.
        for (byDb in listOf(4.0, 6.0)) for (keys in listOf(1, 2, -1)) for (other in listOf("shop", "clips")) for (changing in listOf(emptySet(), setOf("HDMI"))) {
            val tv = tv(knownSoundbar.copy(madeUp = mapOf(elsewhere), changing = changing)) {
                app = "clips"
                connect(Soundbar.GETS_A_KEY_AND_SAYS_NOTHING)
                settings = Settings(Protection(lowerUnprotectedDb = byDb))
                play(null, 45.0)
            }.turnUp()
            tv.run(20.0)
            val before = tv.heard()
            for (evening in 2..3) {
                tv.play(null, 2.0)
                tv.restartGuard()
                tv.app = other
                tv.bypasses = true
                tv.play(speechDb, 60.0)
                repeat(abs(keys)) {
                    if (keys > 0) tv.pressUp() else tv.pressDown()
                    // That is too quick for the guard to see each of them.
                    tv.run(0.1)
                }
                tv.play(null, if (changing.isEmpty()) 5.0 else 45.0)
                tv.bypasses = false
                tv.app = "clips"
                tv.play(speechDb, 60.0)
                val expected = before.map { it + 2.0 * (tv.soundbarStep - 12) }
                assertSame(expected, tv, "evening $evening, changing $changing, $keys keys for $other, turned down by $byDb dB, number ${tv.step}, soundbar at ${tv.soundbarStep}")
            }
            assertEquals(elsewhere.second, tv.saved.madeUp[elsewhere.first])
        }
    }

    /** After "set the volume to 5", some of them are one step quieter, and others as loud as before. */
    @Test
    fun `a number that somebody sets at once on a soundbar makes nothing louder`() {
        val places = mapOf<String, FakeTv.() -> Unit>(
            "on the home screen" to { app = "home" },
            "in a pause" to { play(null, 2.0) },
            "while something else plays" to {
                app = "shop"
                play(speechDb, 10.0)
            },
            "right after a key" to {
                app = "home"
                press(-1)
            },
            "by ear" to {},
        )
        for (soundbar in Soundbar.entries) for ((place, goThere) in places) for (number in listOf(5, 8)) {
            if (number == 8 && place == "right after a key") continue
            val tv = tv(knownSoundbar) { connect(soundbar) }.turnUp()
            tv.run(20.0)
            val before = tv.heard()
            tv.goThere()
            tv.setAtOnce(number)
            // The guard looks less often while nothing plays and nobody presses a key.
            if (place == "on the home screen") tv.nowMs += 200
            tv.run(5.0)
            for (evening in 1..2) {
                tv.app = "film"
                tv.play(speechDb, 60.0)
                val expected = before.map { it + 2.0 * (tv.soundbarStep - 12) }
                val what = "$soundbar, $place, evening $evening, number ${tv.step}, soundbar at ${tv.soundbarStep}"
                // After the key alone, voices would still be as loud as somebody has set them.
                if (place == "right after a key") assertNoLouder(before, tv, what) else assertSame(expected, tv, what)
                tv.play(null, 2.0)
                tv.restartGuard()
            }
        }
    }

    /** The soundbar hears of both. */
    @Test
    fun `neither quick keys nor a single large step on a soundbar make voices quieter that somebody has set by ear`() {
        for (soundbar in Soundbar.entries) for ((keys, largerDb) in listOf(2 to 0.0, 1 to 6.0)) {
            val tv = tv(knownSoundbar) {
                connect(soundbar)
                dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else 2.0 * (it - FakeTv.LOUDEST_STEP) - if (it < 12) largerDb else 0.0 }
            }.turnUp()
            tv.run(20.0)
            val (voices) = tv.heard()
            tv.app = "home"
            repeat(keys) { tv.pressDown() }
            tv.run(5.0)
            tv.app = "film"
            tv.play(speechDb, 60.0)
            assertEquals(voices, tv.heard()[0], 0.3, "$soundbar, $keys keys, the step below 12 is $largerDb dB larger")
        }
    }

    /** While nothing plays, the guard sees several steps at once. And in the end, a soundbar shows how far it has really come. */
    @Test
    fun `a key that is held down on a soundbar changes nothing about what was set by ear`() {
        for (repeats in listOf(-6, 7)) for (lookMs in listOf(50L, 250L)) {
            val tv = tv(knownSoundbar) { connect(Soundbar.GETS_A_KEY) }.turnUp()
            tv.run(20.0)
            val before = listOf(12, 10).associateWith { tv.heardAt(it) }
            tv.heardAt(12)
            tv.app = "home"
            tv.hold(repeats, lookMs)
            tv.run(5.0)
            tv.app = "film"
            for ((step, heard) in before) {
                tv.heardAt(step)
                assertSame(heard, tv, "at step $step after $repeats repeats, one look in $lookMs ms")
            }
        }
    }

    /** There, the number says how far, however it has come about. */
    @Test
    fun `where Android turns a soundbar down itself, a number that somebody sets at once is like any other`() {
        val tv = tv {
            soundbar = Soundbar.HEARS_NOTHING
            play(null, 45.0)
        }.turnUp()
        tv.run(20.0)
        val before = tv.heard()
        tv.app = "home"
        tv.setAtOnce(8)
        tv.run(5.0)
        tv.app = "film"
        tv.play(speechDb, 60.0)
        assertEquals(before[0], tv.heard()[0], 0.3)
        assertNoLouder(before, tv, "after 4 steps at once")
    }

    /** That number says how loud they are. */
    @Test
    fun `a soundbar that comes on with a lower number of its own makes voices no quieter`() {
        for (soundbar in listOf(Soundbar.GETS_A_KEY, Soundbar.SHOWS_ITS_NUMBER)) for (isInStandby in listOf(true, false)) {
            val tv = tv(knownSoundbar) { connect(soundbar) }.turnUp()
            tv.run(20.0)
            val (voices) = tv.heard()
            tv.play(null, 2.0)
            tv.awake = false
            tv.run(600.0)
            if (isInStandby) tv.choose(8)
            tv.run(2.0)
            tv.awake = true
            tv.run(2.0)
            tv.choose(8)
            tv.run(2.0)
            tv.play(speechDb, 60.0)
            assertEquals(voices, tv.heard()[0], 0.3, "$soundbar, in standby $isInStandby")
        }
    }

    /** They follow each number, so it goes on meaning the same. */
    @Test
    fun `headphones that set their volume themselves keep what was set by ear after keys for sound that goes past the guard`() {
        val clips = "clips@Bluetooth"
        val note = HeldVolume(12, -4.0, -6.0)
        val follows = OutputTraits(VolumePlace.AFTER_EFFECT, heard = true)
        val tv = FakeTv(GuardMemory(outputs = mapOf("Bluetooth" to follows), madeUp = mapOf(clips to note)), chosenStep = 12)
        tv.output = "Bluetooth"
        tv.volumePlace = VolumePlace.AFTER_EFFECT
        tv.app = "shop"
        tv.bypasses = true
        tv.play(speechDb, 60.0)
        assertEquals(9, tv.step)
        tv.press(1)
        tv.play(null, 5.0)
        assertEquals(note, tv.saved.madeUp[clips])
    }

    /** There, the number says how loud it is, whatever becomes of the keys. */
    @Test
    fun `where Android turns a soundbar down itself, voices are as loud as set after keys for sound that goes past the guard`() {
        for (key in listOf(1, -1)) for (isNextEvening in listOf(false, true)) {
            val tv = tv {
                soundbar = Soundbar.GETS_A_KEY_AND_SAYS_NOTHING
                play(null, 45.0)
            }.turnUp()
            tv.run(20.0)
            val (before) = tv.heard()
            if (isNextEvening) {
                // The guard will only be sure again after the first silence.
                tv.play(null, 2.0)
                tv.restartGuard()
            }
            tv.app = "shop"
            tv.bypasses = true
            tv.play(speechDb, 60.0)
            tv.press(key)
            tv.play(null, 45.0)
            tv.bypasses = false
            tv.app = "film"
            tv.play(speechDb, 60.0)
            assertEquals(before + 2 * (tv.soundbarStep - 12), tv.heard()[0], 0.3, "key $key, next evening $isNextEvening, number ${tv.step}, soundbar at ${tv.soundbarStep}")
        }
    }

    /** Which step the volume has is only certain a moment later, and by then the next app may be talking already. */
    @Test
    fun `keys pressed just before another app begins say nothing about how loud that one should be`() {
        for (soundbar in Soundbar.entries) for (keys in listOf(-4, -2, 2)) for (later in 0..1) {
            val tv = tv(knownSoundbar) {
                app = "film"
                connect(soundbar)
            }.turnUp()
            tv.run(20.0)
            val before = tv.heard()
            tv.play(null, 2.0)
            tv.app = "news"
            tv.play(speechDb, 60.0)
            repeat(abs(keys)) {
                // Some of them may come a moment after that.
                if (it == abs(keys) - later) tv.app = "film"
                if (keys > 0) tv.pressUp() else tv.pressDown()
                tv.run(0.1)
            }
            tv.app = "film"
            tv.play(speechDb, 60.0)
            tv.play(null, 2.0)
            tv.press(-keys)
            tv.play(speechDb, 60.0)
            assertSame(before, tv, "$soundbar, back at the old number after $keys keys, $later of them a moment later")
        }
    }

    /** The [soundbar] or the headphones after loud videos and a short break. The gain is low and waits, until the next silence shows who sets the volume. */
    private fun afterBreak(soundbar: Soundbar?) = tv {
        this.soundbar = soundbar
        if (soundbar == null) output = "Bluetooth"
        play(null, 45.0)
    }.turnUp().apply {
        run(20.0)
        // Back to the usual number, as the last thing before that.
        play(null, 2.0)
        press(-4)
        awake = false
        run(1_800.0)
        awake = true
        play(null, 2.0)
        play(speechDb, 5.0)
    }

    /** Whoever turns the TV up hears everything with that gain. */
    @Test
    fun `voices stay as loud as somebody has set them before the guard was sure who sets the volume`() {
        for (soundbar in Soundbar.entries + null) for (keys in 1..4) {
            val tv = afterBreak(soundbar)
            tv.press(keys)
            tv.run(60.0)
            val (set) = tv.heard()
            tv.play(null, 45.0)
            tv.play(speechDb, 60.0)
            assertEquals(set, tv.heard()[0], 0.3, "${soundbar ?: "headphones"}, $keys keys")
        }
    }

    /** That does not ask for more, so the voices come back as they would have done anyway. */
    @Test
    fun `voices do not stay quiet after somebody has turned the TV down before the guard was sure who sets the volume`() {
        for (soundbar in Soundbar.entries + null) {
            fun voices(vararg keys: Int) = afterBreak(soundbar).run {
                keys.forEach { press(it) }
                run(60.0)
                play(null, 45.0)
                play(speechDb, 60.0)
                heard()[0]
            }
            val without = voices()
            // With this soundbar, both turn it down.
            val keyDb = if (soundbar == null) 2 else 4
            for (keys in listOf(intArrayOf(-1), intArrayOf(-2, 1), intArrayOf(-1, 1), intArrayOf(1, -1))) {
                assertEquals(without + keyDb * keys.sum(), voices(*keys), 0.3, "${soundbar ?: "headphones"}, keys ${keys.toList()}")
            }
        }
    }

    /** Many start the first film of the evening at once, so there is no silence in which the guard could make sure who sets the volume. */
    @Test
    fun `voices are no quieter because the evening before has ended with something loud`() {
        for (soundbar in Soundbar.entries + null) for (app in listOf("film", "news")) for (loudDb in listOf(6.0, 14.0)) {
            val tv = FakeTv(known, chosenStep = 8)
            tv.soundbar = soundbar
            if (soundbar == null) tv.output = "Bluetooth"
            tv.play(null, 45.0)
            tv.play(speechDb, 200.0)
            val (voices, scream) = tv.heard()
            tv.play(speechDb + loudDb, 15.0)
            tv.sleep(hours = 20.0)
            tv.app = app
            tv.play(speechDb, 5.0)
            val (voicesNow, screamNow) = tv.heard()
            val name = "${soundbar ?: "headphones"}, $app, $loudDb dB too loud the evening before: voices and a scream at $voicesNow and $screamNow dB instead of $voices and $scream"
            assertTrue(abs(voicesNow - voices) < 1 && screamNow < scream + 0.3, name)
        }
    }

    /** The guard still knows what each number was like. */
    @Test
    fun `voices are no quieter at a number at which something loud has played the evening before`() {
        for (soundbar in Soundbar.entries + null) {
            fun voices(loudDb: Double): Double {
                val tv = FakeTv(known, chosenStep = 8)
                tv.soundbar = soundbar
                if (soundbar == null) tv.output = "Bluetooth"
                tv.play(null, 45.0)
                tv.play(speechDb + loudDb, 12.0)
                tv.press(-1)
                tv.run(12.0)
                tv.sleep(hours = 20.0)
                tv.play(speechDb, 5.0)
                tv.press(1)
                tv.run(5.0)
                return tv.heard()[0]
            }
            assertEquals(voices(0.0), voices(14.0), 1.5, "${soundbar ?: "headphones"}")
        }
    }

    /** There, the guard follows what plays from the first moment on. Until it does, something loud should rather be too quiet. */
    @Test
    fun `where it is certain who sets the volume, something loud is no louder at the start of the next evening`() {
        val tv = tv()
        tv.play(speechDb + 14, 15.0)
        val loud = tv.roomDb(speechDb + 14)
        tv.sleep(hours = 20.0)
        tv.play(speechDb + 14, 0.5)
        assertEquals(loud, tv.roomDb(speechDb + 14), 0.3)
    }

    /** Then the same video is likely to go on. */
    @Test
    fun `something loud is no louder after a short break, although the guard is not sure yet who sets the volume`() {
        for (soundbar in Soundbar.entries + null) {
            val tv = FakeTv(known, chosenStep = 8)
            tv.soundbar = soundbar
            if (soundbar == null) tv.output = "Bluetooth"
            tv.sleep(hours = 20.0)
            tv.play(null, 45.0)
            tv.play(speechDb + 14, 15.0)
            val loud = tv.roomDb(speechDb + 14)
            tv.sleep(hours = 0.5)
            tv.play(speechDb + 14, 5.0)
            assertEquals(loud, tv.roomDb(speechDb + 14), 0.3, "${soundbar ?: "headphones"}")
        }
    }

    /** That would come on top of what the volume already makes up for. */
    @Test
    fun `on a soundbar, lifting quiet speech does not make words louder that somebody has turned up`() {
        for (soundbar in Soundbar.entries) for (quietDb in listOf(-10.0, -5.0, 0.0)) {
            /** How loud words are at first and two minutes later. */
            fun words(presses: Int, liftDb: Double): Pair<Double, Double> {
                val tv = tv(knownSoundbar) {
                    connect(soundbar)
                    settings = Settings(Protection(liftQuietSpeechDb = liftDb), subtitles = Subtitles(enabled = true))
                }
                tv.speech = true
                tv.play(speechDb + quietDb, 1.0)
                repeat(presses) {
                    tv.pressUp()
                    tv.run(0.3)
                }
                val atFirst = tv.roomDb(speechDb + quietDb)
                tv.run(120.0)
                return atFirst to tv.roomDb(speechDb + quietDb)
            }
            for (liftDb in listOf(0.0, 3.0, Protection.MAX_LIFT_DB)) {
                val usual = words(presses = 0, liftDb).second
                for (presses in listOf(2, 5, 7)) {
                    val (atFirst, later) = words(presses, liftDb)
                    // They may still be lifted from where somebody has turned them up to, but no further than words that are not quiet.
                    val loudest = if (liftDb == 0.0) atFirst else maxOf(usual, atFirst + minOf(liftDb, -quietDb))
                    val name = "$soundbar, words at $quietDb dB, lifted by $liftDb dB, $presses presses"
                    assertTrue(later in atFirst - 0.3..loudest + 0.5, "$name: from $atFirst to $later dB instead of $loudest at most")
                    if (liftDb > 0) assertTrue(later > usual - 0.5, "$name: $later dB, and $usual dB without the presses")
                }
            }
        }
    }

    /** While sound is moving, Android may show the step of the new output under the name of the old one. */
    @Test
    fun `what is held on the TV has nothing to do with the volume of headphones that connect`() {
        val tv = tv {
            output = "Bluetooth"
            choose(18)
            output = "HDMI"
        }
        tv.turnUp()
        tv.run(5.0)
        val before = tv.heard()
        tv.nameLateMs = 200
        tv.output = "Bluetooth"
        tv.run(5.0)
        tv.output = "HDMI"
        tv.run(5.0)
        assertSame(before, tv, "back on the TV")
    }

    /** Whether it has turned itself down, nobody knows. */
    @Test
    fun `what is loud on a soundbar stays as loud as it was when an app goes past the guard for a while`() {
        for (soundbar in Soundbar.entries) {
            val tv = tv(knownSoundbar) { connect(soundbar) }
            tv.turnUp()
            tv.run(5.0)
            val before = tv.heard()
            tv.bypasses = true
            tv.run(10.0)
            tv.bypasses = false
            tv.run(20.0) { assertNoLouder(before, tv, "$soundbar") }
            assertSame(before, tv, "$soundbar")
        }
    }

    @Test
    fun `an app that goes past the guard right after the volume has gone back is turned down once`() {
        val tv = tv { reports = true }.turnUp()
        tv.run(5.0)
        tv.soundDb = null
        while (tv.step == 12) tv.run(0.05)
        tv.bypasses = true
        tv.play(speechDb, 10.0)
        assertEquals(5, tv.step, "by 6 dB")
    }

    /** That was the guard, and it has sounded the same. So whoever turns the TV up now has never heard it like that. */
    @Test
    fun `after the volume has gone back, a key makes only the voices louder`() {
        val tv = tv().turnUp()
        tv.play(null, 5.0)
        assertEquals(8, tv.step)
        tv.play(speechDb - 6, 5.0)
        val (voices, scream) = tv.heard()
        repeat(2) {
            tv.pressUp()
            tv.run(0.5)
        }
        tv.run(3.0)
        assertSame(listOf(voices + 4, scream), tv, "two steps up")
    }

    @Test
    fun `whoever turns the TV up while the guard is gone hears that`() {
        val tv = tv().turnUp()
        val (voices) = tv.heard()
        tv.restartGuard()
        tv.run(3.0)
        tv.play(null, 5.0)
        assertEquals(8, tv.step, "it has gone back by itself")
        tv.play(speechDb, 5.0)
        tv.restartGuard {
            tv.choose(12)
            emptyMap()
        }
        tv.run(5.0)
        assertEquals(voices + 8, tv.heard()[0], 0.3)
    }

    /** Such a TV does not take any number. */
    @Test
    fun `a TV that does not follow is asked once`() {
        val tv = tv().turnUp()
        tv.run(5.0)
        val before = tv.heard()
        tv.volumePlace = VolumePlace.ELSEWHERE
        tv.play(null, 4.0)
        assertEquals(1, tv.timesSet)
        tv.volumePlace = VolumePlace.BEFORE_EFFECT
        tv.play(speechDb, 5.0)
        assertSame(before, tv, "after that")
    }

    @Test
    fun `a key that is pressed right after the volume has gone back counts`() {
        for (waitS in listOf(0.05, 0.5, 1.5, 2.9, 3.5)) for ((presses, byDb) in listOf(1 to 2, 3 to 6, -1 to -2, -2 to -4)) {
            val tv = tv().turnUp()
            tv.run(5.0)
            val (voices) = tv.heard()
            tv.soundDb = null
            while (tv.step == 12) tv.run(0.05)
            tv.run(waitS)
            repeat(abs(presses)) {
                if (presses > 0) tv.pressUp() else tv.pressDown()
                tv.run(0.2)
            }
            tv.play(speechDb, 5.0)
            assertEquals(8 + presses, tv.step)
            assertEquals(voices + byDb, tv.heard()[0], 0.3, "$presses presses after $waitS s")
            // It was nobody's fault that the volume did not stay where the guard had put it.
            tv.bypasses = true
            tv.run(10.0)
            assertTrue(tv.step < 8 + presses, "$presses presses after $waitS s")
        }
    }

    /** What they have pressed before the pause has nothing to do with it any more. */
    @Test
    fun `whoever turns the TV down soon after the volume has gone back hears just that`() {
        val tv = tv().turnUp()
        val (voices) = tv.heard()
        tv.play(null, 4.5)
        assertEquals(8, tv.step)
        tv.play(speechDb, 2.0)
        tv.pressDown()
        tv.run(3.0)
        assertEquals(voices - 2, tv.heard()[0], 0.3)
    }

    /** One step back up can be the TV or somebody with a remote control. */
    @Test
    fun `whoever turns the TV up by a step just when the volume has gone back by one is not taken for the TV for good`() {
        val tv = tv { run(20.0) }
        tv.pressUp()
        tv.run(5.0)
        val (voices) = tv.heard()
        tv.soundDb = null
        while (tv.step == 9) tv.run(0.05)
        assertEquals(8, tv.step)
        tv.run(0.5)
        tv.pressUp()
        tv.run(10.0)
        assertEquals(9, tv.step, "nobody argues about it")
        tv.play(speechDb, 5.0)
        assertEquals(voices, tv.heard()[0], 0.3, "it sounds as with that number before")
        tv.play(null, 3.0)
        assertEquals(8, tv.step, "the next pause")
        tv.play(speechDb, 5.0)
        assertEquals(voices, tv.heard()[0], 0.3)
    }

    /** It does so with a single step as well. */
    @Test
    fun `a TV that wants to keep its number is asked once in each pause, and the keys count there`() {
        val tv = tv { run(20.0) }
        tv.pressUp()
        tv.run(5.0)
        val (voices) = tv.heard()
        val timesSet = tv.timesSet
        for (pause in 1..3) {
            tv.soundDb = null
            tv.run(30.0) { if (tv.step == 8 + pause - 1 && tv.nowMs - tv.setAtMs >= 300) tv.leaveTurnedDown(8 + pause) }
            assertEquals(pause, tv.timesSet - timesSet)
            tv.pressUp()
            tv.play(speechDb, 5.0)
            assertEquals(voices + 2 * pause, tv.heard()[0], 0.3, "after $pause pauses")
        }
    }

    @Test
    fun `a TV that puts its number back just before somebody presses a key does not get louder than that`() {
        for (waitMs in listOf(50L, 100L, 200L, 400L)) for (presses in listOf(1, 2)) {
            val tv = tv().turnUp()
            tv.run(5.0)
            val (voices) = tv.heard()
            tv.soundDb = null
            while (tv.step == 12) tv.run(0.05)
            tv.leaveTurnedDown(12)
            tv.run(waitMs / 1000.0)
            repeat(presses) {
                tv.pressUp()
                tv.run(0.1)
            }
            tv.play(speechDb, 5.0)
            assertEquals(voices + 2 * presses, tv.heard()[0], 0.3, "$presses presses after $waitMs ms")
        }
    }

    @Test
    fun `an app that goes past the guard is turned down by as much more`() {
        val tv = tv().turnUp()
        tv.run(5.0)
        val before = tv.heard()
        tv.bypasses = true
        tv.run(10.0)
        assertEquals(5, tv.step)
        tv.bypasses = false
        // It takes a moment to be sure that this app comes through now. Nothing of it is turned down twice until then.
        tv.run(0.5)
        assertEquals(5, tv.step)
        assertEquals(before[0] - 6, tv.heard()[0], 0.3)
        tv.run(10.0)
        assertEquals(12, tv.step)
        assertSame(before, tv, "protected again")
    }

    /** Otherwise the tone would seem too faint, and the next one would be louder. */
    @Test
    fun `a check of the output hears its tone as if nothing was held`() {
        val tv = tv(GuardMemory(gains = mapOf("film" to -10.0))) { meterAfterEffect = true }
        tv.turnUp()
        tv.soundDb = null
        tv.run(60.0) {
            // This one puts its number back, so what is held stays held.
            if (tv.step < 12) tv.leaveTurnedDown(12)
            assertTrue((tv.toneDb ?: OutputCheck.TONE_DB) <= OutputCheck.TONE_DB, "a tone of ${tv.toneDb} dB")
        }
        assertEquals(OutputTraits(meterAfterEffect = true, heard = true), tv.saved.outputs["HDMI"])
        assertTrue((tv.saved.held["HDMI"]?.db ?: 0.0) < -5, "${tv.saved.held}")
    }

    /** Whatever the guard does with the volume, only a press of a key and the gain of the app change how loud a soft sound is. */
    @Test
    fun `whatever happens, nobody hears that the volume goes back`() {
        var timesBack = 0
        for (seed in 0 until 100) {
            val random = Random(seed)
            val isBehind = random.nextInt(3) == 0
            val memory = GuardMemory(
                outputs = listOf("HDMI", "Bluetooth").associateWith { OutputTraits(meterAfterEffect = isBehind, heard = true) },
                gains = mapOf("film" to -12.0, "clips" to -9.3, "news" to -4.0),
            )
            val tv = FakeTv(memory, chosenStep = 15, loudestStep = 30)
            tv.dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else 2.0 * (it - 30) }
            tv.meterAfterEffect = isBehind
            tv.run(1.0)
            fun softDb() = tv.roomDb(speechDb - 50)
            // Without the gain of the app.
            val expected = listOf("HDMI", "Bluetooth").associateWithTo(mutableMapOf()) { tv.volumeDb(15) + speechDb - 50 }
            fun press(isUp: Boolean, name: String) = repeat(random.nextInt(1, 9)) {
                if (tv.step !in 12..28) return@repeat
                val before = softDb()
                if (isUp) tv.pressUp() else tv.pressDown()
                tv.run(0.05)
                // The gain can move by itself as well. And right after going down, the meter still hears what was louder.
                val change = if (isUp) 1.0..2.7 else -4.1..-1.3
                assertTrue(softDb() - before in change, "$name, key ${it + 1}: ${softDb()} dB after $before")
                tv.run(random.nextDouble(0.3, 1.0))
                expected[tv.output] = softDb() - tv.status.gainDb
            }
            repeat(40) { n ->
                val event = random.nextInt(12)
                val name = "seed $seed, event $n, number $event"
                when (event) {
                    0, 1 -> {
                        tv.play(speechDb + 12, random.nextDouble(20.0, 400.0))
                        tv.play(speechDb + listOf(-8.0, -4.0, 0.0).random(random), 4.0)
                        press(isUp = true, name)
                    }
                    2, 3 -> tv.play(speechDb + listOf(-8.0, -3.0, 0.0, 6.0, 12.0, 16.0).random(random), random.nextDouble(5.0, 100.0))
                    4, 5, 6 -> {
                        val step = tv.step
                        tv.play(null, 15.0)
                        if (tv.step < step) timesBack++
                    }
                    7, 8 -> {
                        // Right after the volume has gone back, a key may just as well be the TV. Headphones get ten seconds before that.
                        if (tv.soundDb == null) tv.run(15.0)
                        press(isUp = random.nextBoolean(), name)
                    }
                    9 -> tv.app = listOf("film", "clips", "news").random(random)
                    10 -> {
                        // What the guard knows about an app is saved once a minute.
                        tv.run(61.0)
                        val isWatched = random.nextBoolean()
                        tv.restartGuard { if (isWatched) tv.turnDownWithoutGuard() else emptyMap() }
                        tv.run(6.0)
                    }
                    11 -> tv.output = listOf("HDMI", "Bluetooth").random(random)
                }
                tv.run(random.nextDouble(4.3, 12.0))
                // Nobody hears a pause, and the checks of the output change everything in it.
                if (tv.soundDb == null) return@repeat
                assertEquals(expected.getValue(tv.output), softDb() - tv.status.gainDb, 0.6, name)
            }
        }
        assertTrue(timesBack > 100, "$timesBack")
    }

    @Test
    fun `an app that is forgotten starts out without any of that`() {
        // With such small steps, this changes nothing else that would be saved.
        val tv = tv { dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else 0.3 * (it - 80) } }
        tv.pressUp()
        tv.run(61.0)
        assertEquals(setOf("film"), tv.saved.setByEar)
        tv.app = "home screen"
        tv.play(null, 1.0)
        tv.engine.forgetApp("film")
        assertEquals(emptySet(), tv.saved.setByEar)
        tv.run(61.0)
        assertEquals(emptySet(), tv.saved.setByEar)
    }

    @Test
    fun `what the volume of a soundbar makes up for is forgotten with the app as well`() {
        val tv = tv(knownSoundbar) { connect(Soundbar.SHOWS_ITS_NUMBER) }.turnUp()
        tv.run(1.0)
        assertEquals(setOf(GuardMemory.checkKey("film", "HDMI")), tv.saved.madeUp.keys)
        tv.app = "home screen"
        tv.play(null, 1.0)
        tv.engine.forgetApp("film")
        assertEquals(emptyMap(), tv.saved.madeUp)
        tv.run(61.0)
        assertEquals(emptyMap(), tv.saved.madeUp)
    }
}
