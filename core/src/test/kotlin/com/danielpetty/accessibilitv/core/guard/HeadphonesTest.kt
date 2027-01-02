package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.Protection
import com.danielpetty.accessibilitv.core.settings.Settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    /** What the guard remembers of headphones that did this the last time, as measured. */
    private fun measured(place: VolumePlace, meterAfter: Boolean = false) = GuardMemory(outputs = mapOf("Bluetooth" to OutputTraits(place, meterAfter, heard = true)))

    private fun tv(
        steps: Int, share: List<Double>, step: Int, place: VolumePlace = headphones, says: Boolean = false, known: Boolean = false, meterAfter: Boolean = false,
        memory: GuardMemory = if (known) measured(place, meterAfter) else GuardMemory(),
    ) =
        FakeTv(memory, step, steps).apply {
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

    /** Nobody can tell there how loud something may be, and whether nothing arrives because Android has turned it down. */
    @Test
    fun `a step that is silent says nothing about headphones, and whoever turns them up hears something`() {
        for (place in listOf(headphones, VolumePlace.BEFORE_EFFECT)) for (says in listOf(false, true)) for (isKnown in listOf(false, true)) {
            val tv = tv(15, emptyList(), 8, place, says, isKnown)
            tv.dbOfStep = { if (it < 4) Double.NEGATIVE_INFINITY else mediaDb(100.0 * it / 15) }
            tv.soundDb = speechDb
            tv.run(20.0)
            for (step in listOf(3, 8)) {
                tv.choose(step)
                tv.run(12.0)
            }
            val what = "$place, says $says, known $isKnown"
            assertTrue(tv.step >= 4 && tv.roomDb(speechDb) > speechDb + tv.volumeDb(tv.step) - 1, "$what: ${tv.roomDb(speechDb)} dB at step ${tv.step}")
            assertEquals(place, tv.saved.outputs["Bluetooth"]?.volumePlace ?: VolumePlace.BEFORE_EFFECT, what)
        }
    }

    /** For whom the screen is read out, that voice is often the first sound of all. */
    @Test
    fun `new headphones do not keep a voice that reads out the screen too quiet`() = each { steps, share, says ->
        for (step in 2..steps / 3) {
            val tv = tv(steps, share, step, says = says)
            // Two seconds of speech after each step through the menu.
            tv.run(20.0) { tv.otherDb = speechDb.takeIf { tv.nowMs % 5_000 < 2_000 } }
            assertEquals(headphones, tv.saved.outputs["Bluetooth"]?.volumePlace, "step $step of $steps, $share")
            assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 1.0, "step $step of $steps, $share, says $says")
        }
    }

    /** At a higher volume only the tone can tell, and it needs some seconds without any other sound. */
    @Test
    fun `a voice that comes again and again does not use up the tries of the check`() = each { steps, share, _ ->
        for (step in steps / 3..steps) {
            val tv = tv(steps, share, step)
            if (tv.dbOfStep(step) > -OutputCheck.CLEAR_DB) continue
            tv.run(120.0) { tv.otherDb = speechDb.takeIf { tv.nowMs % 9_000 < 500 } }
            tv.otherDb = null
            tv.run(40.0)
            assertEquals(OutputTraits(headphones, heard = true), tv.saved.outputs["Bluetooth"], "step $step of $steps, $share")
        }
    }

    /** The check turns the effect down for a moment. Nobody should miss a word because of that. */
    @Test
    fun `a voice that reads out the screen ends the check`() {
        val tv = tv(15, shares[0], 8)
        while (tv.toneDb == null) tv.run(0.1)
        tv.run(1.0)
        assertNotNull(tv.toneDb)
        tv.otherDb = speechDb
        tv.run(0.2)
        assertNull(tv.toneDb)
    }

    @Test
    fun `headphones that are known are not checked again after every film`() {
        for (place in listOf(headphones, VolumePlace.BEFORE_EFFECT)) {
            val tv = tv(15, shares[0], 4, place)
            tv.run(60.0)
            assertEquals(OutputTraits(place, heard = true), tv.saved.outputs["Bluetooth"])
            tv.soundDb = speechDb
            tv.run(30.0)
            tv.soundDb = null
            tv.run(60.0) { assertNull(tv.toneDb, "$place") }
        }
    }

    /** Some app may have a player for such sounds all the time, and only use it now and then. */
    @Test
    fun `a player that says nothing does not keep the guard from checking`() {
        val tv = tv(15, shares[0], 8)
        tv.otherDb = -150.0
        tv.run(40.0)
        assertEquals(OutputTraits(headphones, heard = true), tv.saved.outputs["Bluetooth"])
    }

    /** Then the guard would keep a film as soft as it is on headphones that it does not know yet. */
    @Test
    fun `nobody sets the volume by the clicks in the menus`() {
        // Some app has a player for something else all the time, and nothing comes out of it. Or its media player goes on, and is next to silent.
        for (player in listOf(null, "others", "media")) {
            val tv = tv(15, shares[0], 5)
            if (player == "others") tv.otherDb = -150.0
            if (player == "media") tv.soundDb = -95.9
            tv.run(30.0) { if (tv.nowMs % 600 < GuardController.TICK_MS) tv.clicksMs += tv.nowMs }
            tv.soundDb = speechDb
            tv.run(10.0)
            assertEquals(headphones, tv.saved.outputs["Bluetooth"]?.volumePlace)
            assertEquals(5, tv.step, "a player: $player")
        }
    }

    /** Some apps beep with a player that is no media, and goes on in silence for a while. */
    private fun FakeTv.beep(seconds: Double) = run(seconds) { otherDb = if (nowMs % 1_200 < 150) -30.0 else -150.0 }

    @Test
    fun `nor by the beeps of a menu, be it the home screen or that of an input that goes past the guard`() = each { steps, share, says ->
        for (step in steps / 5..steps * 3 / 4 step 2) for (restS in listOf(0.0, 20.0)) for (onInput in listOf(false, true)) {
            val tv = tv(steps, share, step, says = says)
            tv.run(1.0)
            tv.isInput = onInput
            tv.bypasses = onInput
            if (onInput) tv.soundDb = speechDb
            tv.beep(60.0)
            assertEquals(emptySet(), tv.saved.chosenByEar)
            // Long enough for the guard to find out who sets the volume, or not.
            tv.run(restS)
            tv.isInput = false
            tv.bypasses = false
            tv.otherDb = null
            tv.soundDb = speechDb
            tv.run(60.0)
            assertEquals(step, tv.step, "$steps steps, $share, says $says, $restS s of rest, an input: $onInput")
        }
    }

    /** It is so quiet that most people do not even notice it. But the meter goes on hearing it for half a second. */
    @Test
    fun `nor by the tone of the check`() = each { steps, share, says ->
        for (step in steps / 5..steps * 3 / 4 step 2) for (then in listOf("it begins", "it ends", "the headphones connect")) for (afterS in listOf(0.1, 0.3, 0.6, 1.0, 2.0)) {
            val tv = tv(steps, share, step, says = says)
            // Some app has a player for something else all the time.
            tv.otherDb = -150.0
            if (then == "the headphones connect") tv.output = "TV speakers"
            while (tv.toneDb == null) tv.run(0.05)
            while (then == "it ends" && tv.toneDb != null) tv.run(0.05)
            tv.output = "Bluetooth"
            tv.run(afterS)
            tv.pressDown()
            tv.run(60.0)
            tv.otherDb = null
            tv.soundDb = speechDb
            tv.run(60.0)
            assertEquals(step - 1, tv.step, "$steps steps, $share, says $says, step $step, $afterS s after $then")
        }
    }

    /** On a new output, everything can be louder or softer than it was. */
    @Test
    fun `nor by what they have heard elsewhere just before`() = each { steps, share, says ->
        for (output in listOf("Bluetooth", "HDMI")) for (step in steps / 5..steps * 3 / 4 step 2) {
            val tv = tv(steps, share, step, says = says)
            tv.output = "TV speakers"
            tv.soundDb = speechDb
            tv.run(20.0)
            tv.output = output
            tv.soundDb = null
            tv.run(0.7)
            tv.pressDown()
            tv.run(60.0)
            tv.soundDb = speechDb
            tv.run(60.0)
            assertEquals(step - 1, tv.step, "$output, $steps steps, $share, says $says, step $step")
        }
    }

    /** Then it does not matter how short the sound is by which they have set it. */
    @Test
    fun `whoever sets the volume by a beep does not get a film that is louder than that`() = each { steps, share, says ->
        // The second is right between two beeps, when the meter shows nothing at all.
        for (step in steps / 5..steps / 2 step 2) for (afterS in listOf(0.1, 0.7)) {
            val tv = tv(steps, share, step, says = says)
            tv.beep(6.0)
            repeat(3) {
                while (tv.nowMs % 1_200 != 0L) tv.beep(0.05)
                tv.beep(afterS)
                tv.pressUp()
                tv.beep(0.6)
            }
            val byEar = tv.roomDb(speechDb)
            tv.beep(10.0)
            tv.run(20.0)
            tv.otherDb = null
            tv.soundDb = speechDb
            tv.run(60.0)
            // Below step 1, there is only silence.
            assertTrue(tv.step == 1 || tv.roomDb(speechDb) < byEar + 1, "${tv.roomDb(speechDb) - byEar} dB louder with $steps steps, $share, says $says, from step $step, now ${tv.step}")
        }
    }

    /** Whoever plays it for a while without touching the volume has settled for that. */
    @Test
    fun `what comes after a game with short sounds is not louder than the game`() = each { steps, share, says ->
        for (step in steps / 5..steps * 3 / 4 step 2) {
            val tv = tv(steps, share, step, says = says)
            fun play(seconds: Double) = tv.run(seconds) { tv.soundDb = if (tv.nowMs % 1_300 < 300) -25.0 else FakeTv.NOTHING_DB }
            play(20.0)
            val game = tv.roomDb(speechDb)
            play(100.0)
            tv.soundDb = null
            tv.run(40.0)
            tv.soundDb = speechDb
            tv.run(60.0)
            assertTrue(tv.roomDb(speechDb) < game + 1, "${tv.roomDb(speechDb) - game} dB louder with $steps steps, $share, says $says, step $step, now ${tv.step}")
        }
    }

    /** Whoever hears only that voice has set the volume by ear as well. */
    @Test
    fun `a voice that was too quiet does not come back louder than somebody has set it`() {
        for (output in listOf("Bluetooth", "TV speakers")) for (first in listOf(3, 6, 9)) for (wanted in listOf(speechDb - 15, speechDb - 30)) for (restart in listOf(false, true)) {
            val tv = tv(15, emptyList(), first).apply { this.output = output }
            fun byVoice(seconds: Double, each: () -> Unit = {}) = tv.run(seconds) {
                tv.otherDb = speechDb
                each()
            }
            byVoice(1.5)
            while (tv.roomDb(speechDb) < wanted && tv.step < 15) {
                tv.pressUp()
                byVoice(0.6)
            }
            // Whoever does nothing for only a moment has not chosen anything yet.
            byVoice(if (tv.step == first) 20.0 else 1.0)
            val byEar = tv.roomDb(speechDb)
            tv.otherDb = null
            if (restart) tv.restartGuard()
            tv.run(60.0)
            byVoice(120.0) {
                val louder = if (tv.effectInPlace && !tv.muted) tv.roomDb(speechDb) - byEar else 0.0
                assertTrue(louder < 0.5, "$louder dB louder on $output, first $first, now ${tv.step}, restart $restart")
            }
            assertEquals(headphones, tv.saved.outputs[output]?.volumePlace)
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

    /** How far a sudden sound may stand out from speech. Close to full volume nothing can tell who sets it, and it makes hardly any difference. */
    private fun mostDb(tv: FakeTv, step: Int) = 6 + tv.dbOfStep(step).let { if (it > -OutputCheck.CLEAR_DB) -it else 0.0 }

    /** The headphones have been off, and connect again. */
    private fun FakeTv.connect(place: VolumePlace) {
        output = "TV speakers"
        run(20.0)
        volumePlace = place
        output = "Bluetooth"
    }

    /** Android turns the sound down ahead of the effect then, so the limits have to follow the volume. */
    @Test
    fun `headphones that connect without setting the volume themselves are found out as well`() = each { steps, share, says ->
        for (step in 1..steps) for (quietS in listOf(0, 40)) {
            val tv = tv(steps, share, step, says = says, known = true)
            tv.soundDb = speechDb.takeIf { quietS == 0 }
            tv.connect(VolumePlace.BEFORE_EFFECT)
            tv.run(quietS.toDouble())
            tv.soundDb = speechDb
            tv.run(5.0)
            fun check() = (tv.roomDb(speechDb + 22) - tv.roomDb(speechDb)).let { assertTrue(it < mostDb(tv, step), "step $step of $steps, $share, says $says, $quietS s of silence: $it dB above speech") }
            // Unless Android says so, that takes a moment of silence.
            if (says || quietS > 0) check()
            tv.soundDb = null
            tv.run(40.0)
            tv.soundDb = speechDb
            tv.run(5.0)
            check()
        }
    }

    /**
     * Once they have done that, they may do it again. So then everything is held down from the start, whatever they do this time.
     * When that is not right it soon shows, as it does with new headphones.
     */
    @Test
    fun `headphones that have changed before are held down until it is clear what they do now`() = each { steps, share, says ->
        for (step in 1..steps) for (before in listOf(headphones, VolumePlace.BEFORE_EFFECT)) for (now in listOf(headphones, VolumePlace.BEFORE_EFFECT)) {
            val tv = tv(steps, share, step, says = says, known = true)
            tv.connect(VolumePlace.BEFORE_EFFECT)
            tv.run(60.0)
            tv.connect(before)
            tv.run(60.0)
            tv.connect(now)
            tv.soundDb = speechDb
            // One step, to see that there are other headphones now.
            tv.run(0.05)
            val case = "step $step of $steps, $share, says $says, $now after $before"
            tv.run(20.0) {
                if (!tv.effectInPlace || tv.muted) return@run
                val aboveDb = tv.roomDb(speechDb + 22) - speechDb - tv.volumeDb(step)
                assertTrue(aboveDb < mostDb(tv, step), "$case: $aboveDb dB above speech")
            }
            if (says && tv.step == step || step in 2..steps / 3) assertEquals(speechDb + tv.volumeDb(step), tv.roomDb(speechDb), 1.0, case)
        }
    }

    /** Behind the effect, the meter hears what the guard has turned down. Without knowing that, a loud video would seem to be quieter than it is. */
    @Test
    fun `headphones that have changed before do not make the guard forget where the meter sits`() {
        for (steps in listOf(15, 25)) for (step in steps / 5..steps * 4 / 5 step 2) for (now in listOf(headphones, VolumePlace.BEFORE_EFFECT)) for (restart in listOf(false, true)) {
            val (behind, ahead) = listOf(true, false).map { meterAfter ->
                val tv = tv(steps, shares[1], step, says = true, known = true, meterAfter = meterAfter)
                for (place in listOf(VolumePlace.BEFORE_EFFECT, headphones)) {
                    tv.connect(place)
                    tv.run(60.0)
                }
                assertEquals(setOf("Bluetooth"), tv.saved.changing)
                // From now on, it is never silent long enough to measure anything.
                tv.soundDb = speechDb
                tv.connect(now)
                if (restart) tv.restartGuard()
                tv.run(20.0)
                tv.soundDb = speechDb + 10
                tv.run(60.0)
                listOf(tv.roomDb(speechDb + 10), tv.roomDb(speechDb + 26))
            }
            for ((a, b) in behind zip ahead) assertTrue(a < b + 1, "step $step of $steps, $now, restart $restart: $behind instead of $ahead dB")
        }
    }

    /** Near full volume nothing can tell, so whatever is noted there is only a guess. */
    @Test
    fun `headphones that begin at full volume have not changed when it shows what they do`() {
        for (share in shares) {
            val tv = tv(15, share, 15)
            tv.run(60.0)
            tv.choose(4)
            tv.soundDb = speechDb
            tv.run(10.0)
            assertEquals(headphones, tv.saved.outputs["Bluetooth"]?.volumePlace, "$share")
            assertEquals(emptySet(), tv.saved.changing, "$share")
        }
    }

    /** And should Android ever stop to say so, the guard finds out for itself. */
    @Test
    fun `what Android said the last time does not count when headphones connect again`() = each { steps, share, _ ->
        for (step in 1..steps) {
            val tv = tv(steps, share, step, says = true, known = true)
            tv.soundDb = speechDb
            tv.run(20.0)
            tv.reports = false
            tv.soundDb = null
            tv.connect(VolumePlace.BEFORE_EFFECT)
            tv.run(40.0)
            tv.soundDb = speechDb
            tv.run(5.0)
            val aboveDb = tv.roomDb(speechDb + 22) - tv.roomDb(speechDb)
            assertTrue(aboveDb < mostDb(tv, step), "step $step of $steps, $share: $aboveDb dB above speech")
        }
    }

    /** Music can go on while the TV is in standby. */
    @Test
    fun `Android is asked again when the TV wakes up`() = each { steps, share, _ ->
        for (step in 1..steps) {
            val tv = tv(steps, share, step, says = true, known = true)
            tv.soundDb = speechDb
            tv.run(60.0)
            tv.awake = false
            tv.run(60.0)
            tv.volumePlace = VolumePlace.BEFORE_EFFECT
            tv.awake = true
            tv.run(10.0)
            val aboveDb = tv.roomDb(speechDb + 22) - tv.roomDb(speechDb)
            assertTrue(aboveDb < mostDb(tv, step), "step $step of $steps, $share: $aboveDb dB above speech")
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
            // The same when the TV wakes up, even if a film starts right away and Android is asked at once.
            tv.awake = false
            tv.run(60.0)
            tv.awake = true
            tv.volumePlace = VolumePlace.BEFORE_EFFECT
            tv.soundDb = speechDb
            tv.run(4.0)
            tv.volumePlace = headphones
            tv.run(60.0)
            assertEquals(emptySet(), tv.saved.changing, "step $step of $steps, $share, known $known")
        }
    }

    /** Many films do. That says nothing about headphones, and nobody should have to wait for the first words to hear anything. */
    @Test
    fun `a film that begins softly is as loud as it should be`() = each { steps, share, says ->
        for (step in 1..steps) for (softDb in listOf(-40.0, -55.0)) for (quietS in listOf(0, 40)) for (meterAfter in listOf(false, true)) {
            val tv = tv(steps, share, step, says = says, known = true, meterAfter = meterAfter)
            val case = "step $step of $steps, $share, says $says, $softDb dB after $quietS s, meter after effect: $meterAfter"
            tv.run(quietS.toDouble())
            tv.soundDb = softDb
            tv.run(3.0)
            tv.run(120.0) { assertEquals(softDb + tv.volumeDb(step), tv.roomDb(softDb), 1.0, case) }
            // The voices are quiet at first as well.
            for (voicesDb in listOf(speechDb - 6, speechDb)) {
                tv.soundDb = voicesDb
                tv.run(1.0)
                assertEquals(voicesDb + tv.volumeDb(step), tv.roomDb(voicesDb), 1.0, case)
            }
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
            // An alarm is as loud as Android lets it be.
            tv.othersDbOfStep = { -12.0 }
            tv.otherDb = 0.0
            tv.run(20.0)
            // Some go off again and again, and the meter goes on hearing each one for a moment.
            repeat(20) {
                tv.otherDb = null
                tv.run(1.0)
                tv.otherDb = 0.0
                tv.run(0.3)
            }
            tv.otherDb = null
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
            val tv = tv(15, shares[1], 5, VolumePlace.BEFORE_EFFECT, says = !measured)
            if (measured) tv.run(60.0)
            tv.soundDb = -20.0
            tv.run(60.0)
            assertEquals(!measured, tv.questions > 0 && tv.saved.outputs["Bluetooth"] == null)
            val gain = tv.setting!!.inputGainDb
            // Somebody changes a setting of the headphones.
            tv.volumePlace = headphones
            tv.run(5.0)
            if (measured) {
                assertEquals(VolumePlace.BEFORE_EFFECT, tv.saved.outputs.getValue("Bluetooth").volumePlace, "only another check can tell")
                tv.run(60.0)
                assertTrue(tv.setting!!.inputGainDb > gain - 8, "what cannot be right says nothing about how loud the app is")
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

    /**
     * Until the guard knows such headphones, everything is too quiet, and whoever turns them up does so by ear. That has to last.
     * The same goes for headphones that did something else the last time.
     */
    @Test
    fun `nothing gets louder once somebody has set headphones by ear that the guard does not know`() = each { steps, share, says ->
        val other = measured(VolumePlace.BEFORE_EFFECT)
        for (memory in listOf(GuardMemory(), other, other.copy(changing = setOf("Bluetooth")))) for (first in listOf(steps / 5, steps * 2 / 5, steps * 3 / 5)) for (waits in listOf(1.5, 40.0)) for (wanted in listOf(speechDb - 15, speechDb - 25, speechDb - 35)) for (restart in listOf(false, true)) {
            val tv = tv(steps, share, first, says = says, memory = memory)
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
            val found = tv.saved.outputs["Bluetooth"]
            // Those that have changed are new again after a restart, and a film does not always tell.
            if (restart && found == OutputTraits() && "Bluetooth" in tv.saved.changing) continue
            assertEquals(headphones, found?.volumePlace)
            assertTrue(tv.roomDb(speechDb) > byEar - 6, "${byEar - tv.roomDb(speechDb)} dB quieter with $steps steps, $share, says $says, first $first, now ${tv.step}")
        }
    }
}
