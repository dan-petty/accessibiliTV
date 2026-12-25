package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.Protection
import com.danielpetty.accessibilitv.core.settings.Settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Headphones that set the volume themselves. Android plays at full volume then, but not at the three lowest steps, because
 * some headphones are too loud even there.
 */
class HeadphonesTest {
    private val speechDb = GuardController.SPEECH_LUFS - 2.5
    private val headphones = VolumePlace.AFTER_EFFECT

    /** What Android leaves of the highest step at the steps 1, 2 and 3: in the versions 10 and 11, from 12 to 14, and later. */
    private val shares = listOf(listOf(0.5, 0.7, 0.85), listOf(0.6, 0.8, 0.9), emptyList())

    private fun tv(
        steps: Int, share: List<Double>, step: Int, place: VolumePlace = headphones, says: Boolean = false, known: Boolean = false, meterAfter: Boolean = false,
    ) =
        FakeTv(GuardMemory(outputs = if (known) mapOf("Bluetooth" to OutputTraits(place, meterAfter, heard = true)) else emptyMap()), step, steps).apply {
            output = "Bluetooth"
            volumePlace = place
            meterAfterEffect = meterAfter
            reports = says
            dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else mediaDb(100.0 * it / steps) }
            dbAnyway = { share.getOrNull(it - 1)?.let { part -> mediaDb(100.0 * (steps * part).toInt() / steps) } ?: 0.0 }
        }

    private fun each(test: (steps: Int, share: List<Double>, says: Boolean) -> Unit) {
        for (steps in listOf(15, 25)) for (share in shares) for (says in listOf(false, true)) test(steps, share, says)
    }

    @Test
    fun `a sudden sound is held down at every step`() = each { steps, share, says ->
        for (step in 1..steps) {
            val tv = tv(steps, share, step, says = says, known = true)
            tv.soundDb = speechDb
            tv.run(30.0)
            val speech = tv.roomDb(speechDb)
            assertEquals(speechDb + tv.volumeDb(step), speech, 0.5, "step $step of $steps, $share")
            assertTrue(tv.roomDb(speechDb + 22) < speech + 6, "step $step of $steps, $share, says $says: ${tv.roomDb(speechDb + 22) - speech} dB above speech")
        }
    }

    @Test
    fun `what Android turns down anyway is not taken for the volume`() = each { steps, share, _ ->
        for (known in listOf(false, true)) for (place in listOf(headphones, VolumePlace.BEFORE_EFFECT)) for (step in 1..steps) {
            val tv = tv(steps, share, step, place, known = known)
            // Close to full volume it makes no difference where the volume sits, so nothing can tell.
            if (tv.dbAnyway(step) - tv.dbOfStep(step) < OutputCheck.CLEAR_DB) continue
            tv.run(120.0)
            assertEquals(OutputTraits(place, heard = true), tv.saved.outputs["Bluetooth"], "step $step of $steps, $share, known $known")
        }
    }

    @Test
    fun `new headphones do not stay silent through the first film`() = each { steps, share, says ->
        for (step in 2..steps / 3) {
            val tv = tv(steps, share, step, says = says)
            tv.soundDb = speechDb
            tv.run(15.0)
            assertEquals(headphones, tv.saved.outputs.getValue("Bluetooth").volumePlace, "step $step of $steps, $share")
            assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 1.0, "step $step of $steps, $share, says $says")
        }
    }

    /** Without the protection, nothing of what they hear is turned down for nothing. And a few seconds with it are too short to get used to that. */
    @Test
    fun `whoever listens without the protection keeps the volume`() = each { steps, share, says ->
        for (step in 1..steps step 2) for (restarts in listOf(false, true)) for (switchedOn in listOf("never", "during the film", "after it")) {
            val tv = tv(steps, share, step, says = says)
            tv.run(60.0) { tv.soundDb = speechDb }
            // Louder than it seems, because so far the guard thinks that the volume comes first.
            tv.settings = Settings(protection = Protection(enabled = false))
            tv.run(60.0)
            assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 0.5)
            if (switchedOn == "during the film") {
                tv.settings = Settings()
                tv.run(5.0)
            }
            tv.soundDb = null
            if (restarts) tv.restartGuard()
            if (switchedOn != "never") tv.settings = Settings()
            // Now the guard finds out.
            tv.run(60.0)
            tv.soundDb = speechDb
            tv.run(1.0)
            val case = "step $step of $steps, $share, says $says, restarts $restarts, switched on: $switchedOn"
            assertEquals(step, tv.step, case)
            assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 1.5, case)
        }
    }

    /** Android turns the sound down ahead of the effect then, so the limits have to follow the volume. */
    @Test
    fun `headphones that connect without setting the volume themselves are found out as well`() = each { steps, share, says ->
        for (step in 1..steps) for (quietS in listOf(0, 40)) {
            val tv = tv(steps, share, step, says = says, known = true)
            tv.output = "TV speakers"
            tv.soundDb = speechDb.takeIf { quietS == 0 }
            tv.run(20.0)
            tv.output = "Bluetooth"
            tv.volumePlace = VolumePlace.BEFORE_EFFECT
            tv.run(quietS.toDouble())
            tv.soundDb = speechDb
            tv.run(35.0)
            val volumeDb = tv.dbOfStep(step)
            // Close to full volume nothing can tell, and it makes hardly any difference.
            val mostDb = if (volumeDb > -OutputCheck.CLEAR_DB) 6 - volumeDb else 6.0
            fun check() = (tv.roomDb(speechDb + 22) - tv.roomDb(speechDb)).let { assertTrue(it < mostDb, "step $step of $steps, $share, says $says, $quietS s of silence: $it dB above speech") }
            // The louder they play, the less the first film can tell.
            if (says || quietS > 0 || volumeDb < tv.dbAnyway(step) - 32) check()
            tv.soundDb = null
            tv.run(40.0)
            tv.soundDb = speechDb
            tv.run(5.0)
            check()
        }
    }

    /** And should Android ever stop to say so, the guard listens for itself. */
    @Test
    fun `what Android said the last time does not count when headphones connect again`() = each { steps, share, _ ->
        for (step in 1..steps) {
            val tv = tv(steps, share, step, says = true, known = true)
            if (tv.dbOfStep(step) >= tv.dbAnyway(step) - 32) continue
            tv.soundDb = speechDb
            tv.run(20.0)
            tv.output = "TV speakers"
            tv.run(20.0)
            tv.reports = false
            tv.output = "Bluetooth"
            tv.volumePlace = VolumePlace.BEFORE_EFFECT
            tv.run(35.0)
            val aboveDb = tv.roomDb(speechDb + 22) - tv.roomDb(speechDb)
            assertTrue(aboveDb < 6, "step $step of $steps, $share: $aboveDb dB above speech")
        }
    }

    /** Some of them say a few seconds later that they set the volume themselves. */
    @Test
    fun `nothing is measured before headphones have said what they can do`() = each { steps, share, says ->
        for (step in 1..steps) for (known in listOf(false, true)) {
            val tv = tv(steps, share, step, says = says, known = known)
            tv.output = "TV speakers"
            tv.run(60.0)
            tv.output = "Bluetooth"
            tv.volumePlace = VolumePlace.BEFORE_EFFECT
            tv.run(4.0)
            tv.volumePlace = headphones
            tv.run(60.0) {
                val found = tv.saved.outputs["Bluetooth"]
                assertTrue(found == null || found.volumePlace == headphones || tv.dbOfStep(step) > -OutputCheck.CLEAR_DB, "step $step of $steps, $share, known $known")
            }
        }
    }

    @Test
    fun `a film that begins softly is soon as loud as it should be`() = each { steps, share, says ->
        for (step in 1..steps) for (softDb in listOf(-40.0, -55.0)) for (meterAfter in listOf(false, true)) {
            val tv = tv(steps, share, step, says = says, known = true, meterAfter = meterAfter)
            tv.soundDb = softDb
            tv.run(120.0)
            tv.soundDb = speechDb
            tv.run(12.0)
            assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 1.0, "step $step of $steps, $share, says $says, $softDb dB, meter after effect: $meterAfter")
            if (meterAfter) continue
            tv.soundDb = softDb
            tv.run(120.0)
            tv.soundDb = speechDb
            tv.run(0.5)
            assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 1.0, "the next soft scene is nothing new, step $step of $steps, $share")
        }
    }

    /** Not even when the sound is as loud as it can be, because that is when the limits have to stay where they are. */
    @Test
    fun `nothing on a TV that turns the sound down first looks like headphones`() = each { steps, share, _ ->
        for (step in 1..steps) {
            val tv = tv(steps, share, step, VolumePlace.BEFORE_EFFECT)
            fun check() = assertTrue(tv.saved.outputs["Bluetooth"]?.volumePlace != headphones, "step $step of $steps")
            tv.soundDb = 0.0
            tv.run(60.0)
            check()
            tv.soundDb = speechDb
            tv.alarmDb = -12.0
            tv.run(20.0)
            tv.alarmDb = null
            tv.run(20.0)
            check()
            // The meter still hears for a moment what was louder.
            tv.soundDb = 0.0
            repeat(30) {
                tv.choose(if (tv.step == step) 1 else step)
                tv.run(1.5)
            }
            check()
        }
    }

    /** Where the TV or a soundbar sets the volume, everything gets to the effect at full level. */
    @Test
    fun `what the meter still hears of the output before says nothing about headphones`() {
        for (step in listOf(5, 8)) {
            val tv = tv(15, emptyList(), step, VolumePlace.ELSEWHERE).apply { output = "HDMI" }
            tv.soundDb = -10.0
            tv.run(10.0)
            tv.output = "Bluetooth"
            // Sound that moves takes its time.
            tv.run(2.5)
            tv.volumePlace = VolumePlace.BEFORE_EFFECT
            tv.run(10.0)
            assertTrue(tv.saved.outputs["Bluetooth"]?.volumePlace != headphones, "step $step")
        }
    }

    /** Android adds that after the volume, so the sound is louder there than full scale can be at this step. */
    @Test
    fun `an app that boosts its own sound does not lift the limits`() {
        for (says in listOf(false, true)) for (output in listOf("TV speakers", "HDMI", "Bluetooth")) for (step in 1..14) {
            // Android itself has to say so where it could just as well be headphones.
            if (output == "Bluetooth" && !says) continue
            val tv = tv(15, emptyList(), step, VolumePlace.BEFORE_EFFECT, says = says).apply { this.output = output }
            tv.soundDb = speechDb
            tv.run(10.0)
            val limit = tv.setting!!.limiterThresholdDb
            tv.soundDb = 8.0
            tv.run(300.0) { assertTrue(tv.setting!!.limiterThresholdDb <= limit + 0.01, "step $step, says $says, $output") }
            assertTrue(tv.saved.outputs[output] == null && tv.questions <= if (says) 12 else 60, "${tv.saved.outputs[output]} after ${tv.questions} questions")
        }
    }

    @Test
    fun `a meter behind the effect does not hide what headphones do`() = each { steps, share, _ ->
        for (known in listOf(false, true)) for (place in listOf(headphones, VolumePlace.BEFORE_EFFECT)) for (step in 1..steps) {
            val tv = tv(steps, share, step, place, known = known).apply { meterAfterEffect = true }
            if (tv.dbAnyway(step) - tv.dbOfStep(step) < OutputCheck.CLEAR_DB) continue
            tv.run(120.0)
            assertEquals(OutputTraits(place, meterAfterEffect = true, heard = true), tv.saved.outputs["Bluetooth"], "step $step of $steps, $share, known $known")
            // Somebody changes a setting of the headphones.
            val other = if (place == headphones) VolumePlace.BEFORE_EFFECT else headphones
            tv.volumePlace = other
            tv.restartGuard()
            tv.run(60.0)
            assertEquals(OutputTraits(other, meterAfterEffect = true, heard = true), tv.saved.outputs["Bluetooth"], "step $step of $steps, $share, other than before")
        }
    }

    @Test
    fun `what cannot be right is looked at again`() {
        for (measured in listOf(false, true)) {
            val tv = tv(15, shares[1], 8, VolumePlace.BEFORE_EFFECT, says = !measured)
            if (measured) tv.run(60.0)
            tv.soundDb = -10.0
            tv.run(60.0)
            assertEquals(!measured, tv.questions > 0 && tv.saved.outputs["Bluetooth"] == null)
            // Somebody changes a setting of the headphones.
            tv.volumePlace = headphones
            tv.run(5.0)
            if (measured) {
                assertEquals(VolumePlace.BEFORE_EFFECT, tv.saved.outputs.getValue("Bluetooth").volumePlace, "only another check can tell")
                tv.soundDb = null
                tv.run(40.0)
            }
            assertEquals(headphones, tv.saved.outputs.getValue("Bluetooth").volumePlace, "measured $measured")
        }
    }

    /** Each time, the guard turns the volume down to the step that sounds the same once nothing is turned down for nothing any more. */
    @Test
    fun `whoever presses a second time while the guard puts new headphones right does not get everything back at once`() {
        for (afterMs in 50L..600L step 50) for (questions in 0..12) {
            val tv = tv(15, shares[1], 5)
            tv.soundDb = speechDb
            while (tv.saved.outputs["Bluetooth"]?.volumePlace != headphones) tv.run(0.05)
            tv.pressUp()
            val byEar = tv.roomDb(speechDb)
            tv.run(afterMs / 1000.0)
            tv.questionsBefore = questions
            tv.duringStep = { tv.pressUp() }
            tv.run(3.0) { assertTrue(tv.roomDb(speechDb) < byEar + 11, "${tv.roomDb(speechDb) - byEar} dB louder, pressed $afterMs ms later, after $questions questions") }
            assertTrue(tv.step <= 2, "step ${tv.step}, pressed $afterMs ms later, after $questions questions")
        }
    }

    /** The TV can take over the volume a little after the guard has looked for the first time. */
    @Test
    fun `where the volume cannot be changed any more, the sound comes back slowly`() {
        val tv = tv(15, emptyList(), 11).apply { output = "HDMI" }
        tv.soundDb = speechDb
        tv.run(1.0)
        tv.volumePlace = VolumePlace.ELSEWHERE
        tv.run(60.0)
        val before = tv.roomDb(speechDb)
        assertEquals(speechDb + 2 * tv.dbOfStep(11), before, 2.0, "so far it is too quiet")
        tv.soundDb = null
        tv.run(60.0)
        assertEquals(VolumePlace.ELSEWHERE, tv.saved.outputs.getValue("HDMI").volumePlace)
        tv.soundDb = speechDb
        var seconds = 0
        repeat(30) {
            tv.run(1.0) { assertTrue(tv.roomDb(speechDb) < before + 2.0 + seconds, "${tv.roomDb(speechDb) - before} dB louder after $seconds s") }
            seconds++
        }
        assertEquals(speechDb + tv.dbOfStep(11), tv.roomDb(speechDb), 1.0)
    }

    /** What is turned down for nothing can be all that keeps a meter behind the effect from hearing anything. */
    @Test
    fun `what was turned down for nothing also comes back when it leaves nothing to hear`() = each { steps, share, says ->
        for (step in 1..3) for (place in listOf(headphones, VolumePlace.BEFORE_EFFECT)) {
            val tv = tv(steps, share, step, says = says, meterAfter = true)
            tv.run(60.0) { tv.soundDb = speechDb }
            // Time enough for the checks to find that out.
            tv.run(60.0) { tv.soundDb = null }
            tv.output = "HDMI"
            tv.run(10.0)
            // This time, the headphones may leave the volume to Android.
            tv.volumePlace = place
            tv.output = "Bluetooth"
            tv.soundDb = speechDb
            tv.run(120.0)
            assertEquals(speechDb + tv.volumeDb(tv.step), tv.roomDb(speechDb), 1.0, "step $step of $steps, $share, says $says, $place")
        }
    }

    @Test
    fun `without an effect nothing is turned down for nothing, so the volume stays as it is`() {
        val tv = tv(15, shares[1], 12, says = true).apply { refusesEffect = true }
        tv.soundDb = speechDb
        tv.run(25.0)
        tv.refusesEffect = false
        // The guard tries again less and less often, and gives the volume back once it works.
        tv.run(40.0)
        assertEquals(headphones, tv.saved.outputs.getValue("Bluetooth").volumePlace)
        assertEquals(12, tv.step)
        assertEquals(speechDb + tv.dbOfStep(12), tv.roomDb(speechDb), 1.0)
    }

    /** Until the guard knows such headphones, everything is too quiet, and whoever turns them up does so by ear. That has to last. */
    @Test
    fun `nothing gets louder once somebody has set new headphones by ear`() = each { steps, share, says ->
        for (first in listOf(steps / 5, steps * 2 / 5, steps * 3 / 5)) for (waits in listOf(1.5, 40.0)) for (wanted in listOf(speechDb - 15, speechDb - 25, speechDb - 35)) for (restart in listOf(false, true)) {
            val tv = tv(steps, share, first, says = says)
            tv.soundDb = speechDb
            tv.run(waits)
            while (tv.roomDb(speechDb) < wanted && tv.step < steps) {
                tv.pressUp()
                tv.run(0.6)
            }
            // Whoever does nothing for only a moment has not chosen anything yet.
            if (tv.step == first && waits < 10) continue
            tv.run(1.0)
            val byEar = tv.roomDb(speechDb)
            fun play(seconds: Double) = tv.run(seconds) {
                val louder = if (tv.effectInPlace && !tv.muted) tv.roomDb(speechDb) - byEar else 0.0
                assertTrue(louder < 0.5, "$louder dB louder with $steps steps, $share, says $says, first $first, now ${tv.step}")
            }
            play(120.0)
            tv.soundDb = null
            tv.run(60.0)
            if (restart) tv.restartGuard()
            tv.soundDb = speechDb
            play(300.0)
            assertEquals(headphones, tv.saved.outputs.getValue("Bluetooth").volumePlace)
            assertTrue(tv.roomDb(speechDb) > byEar - 6, "${byEar - tv.roomDb(speechDb)} dB quieter with $steps steps, $share, says $says, first $first, now ${tv.step}")
        }
    }
}
