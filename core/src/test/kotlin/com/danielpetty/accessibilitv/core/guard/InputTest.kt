package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Channels and HDMI inputs of the TV itself. No app plays them, and on most TVs their sound goes past everything that is here. */
class InputTest {
    private val speechDb = GuardController.SPEECH_LUFS - 2.5
    private val known = GuardMemory(outputs = mapOf("HDMI" to OutputTraits(heard = true)))

    private fun tv(memory: GuardMemory = known, chosenStep: Int = 15, change: FakeTv.() -> Unit = {}) = FakeTv(memory, chosenStep).apply {
        soundDb = speechDb
        change()
    }

    /** Somebody changes to a channel or to what is on the HDMI cable. */
    private fun FakeTv.showInput(db: Double = speechDb, bridged: Boolean = false) {
        app = "tv"
        isInput = true
        bypasses = !bridged
        soundDb = db
    }

    private fun FakeTv.open(name: String, db: Double? = speechDb) {
        app = name
        isInput = false
        bypasses = false
        soundDb = db
    }

    /** Something that is no media talks for [voiceS] seconds out of every [everyS]. That always goes through the mixer. */
    private fun FakeTv.runWithVoice(seconds: Double, voiceS: Double, everyS: Double = Double.MAX_VALUE, each: () -> Unit) {
        val startMs = nowMs
        run(seconds) {
            otherDb = speechDb.takeIf { (nowMs - startMs) / 1000.0 % everyS < voiceS }
            each()
        }
        otherDb = null
    }

    @Test
    fun `an input turns the TV down for as long as it is shown`() {
        val tv = tv()
        tv.run(20.0)
        for (next in listOf("home", "film")) {
            tv.showInput()
            tv.run(5.5) { assertEquals(15, tv.step, "it may still be silent") }
            tv.run(1.5)
            tv.run(600.0) { assertEquals(12, tv.step) }
            assertEquals(Coverage.BYPASSED, tv.status.coverage)
            assertTrue(tv.status.isInput && tv.status.isUnprotected && tv.status.volumeLowered && tv.status.isLoweringDoubtful, "${tv.status}")
            tv.open(next, speechDb.takeIf { next == "film" })
            tv.run(2.0)
            assertEquals(15, tv.step)
            assertFalse(tv.status.isInput || tv.status.isUnprotected, "${tv.status}")
            tv.run(10.0)
        }
        assertEquals(0, tv.timesMuted)
    }

    @Test
    fun `an app that is opened from an input is protected at once, and nobody is warned of it`() {
        // Some films start with a few single sounds.
        for (apartMs in listOf(50L, 1_500L)) {
            val warnings = Warnings()
            val tv = tv()
            tv.showInput()
            tv.run(20.0)
            tv.open("film")
            val startMs = tv.nowMs
            tv.run(20.0) {
                val isDue = warnings.isDue(tv.status, tv.nowMs)
                if (tv.nowMs > startMs + 50) assertFalse(isDue || tv.status.isUnprotected, "${tv.nowMs - startMs} ms")
                tv.soundDb = if ((tv.nowMs - startMs) % apartMs < 300) speechDb else FakeTv.NOTHING_DB
            }
            assertEquals(15, tv.step)
        }
    }

    @Test
    fun `there is a warning, whatever else the same app has shown before`() {
        val warnings = Warnings()
        val tv = tv { app = "tv" }
        // Channels from the internet are played by the app itself.
        tv.run(300.0)
        assertEquals(true, tv.saved.goesThrough("tv", "HDMI") ?: true)
        tv.showInput()
        val due = mutableListOf<Double>()
        val startMs = tv.nowMs
        tv.run(3_600.0) { if (warnings.isDue(tv.status, tv.nowMs)) due += (tv.nowMs - startMs) / 1000.0 }
        assertEquals(1, due.size)
        assertEquals(9.0, due.single(), 0.5)
        assertFalse(tv.status.isDoubtful)
    }

    @Test
    fun `however often somebody changes between an input and channels from the internet, it takes no longer to notice`() {
        val tv = tv()
        repeat(8) {
            tv.showInput()
            tv.run(7.0)
            assertEquals(12, tv.step, "input $it")
            tv.open("tv")
            tv.run(0.15)
            tv.run(4.85) { assertEquals(Coverage.PROTECTED, tv.status.coverage, "channel $it") }
            assertEquals(15, tv.step, "channel $it")
        }
    }

    /** A screen reader also reads out the warning of the guard itself. */
    @Test
    fun `a voice over an input is no proof that the guard holds the input`() {
        val tv = tv()
        tv.showInput()
        tv.run(20.0)
        for ((voiceS, everyS) in listOf(3.0 to 20.0, 9.0 to 60.0, 1.5 to 3.5, 60.0 to 90.0)) {
            tv.runWithVoice(600.0, voiceS, everyS) { assertEquals(12 to Coverage.BYPASSED, tv.step to tv.status.coverage, "$voiceS of $everyS s") }
        }
    }

    @Test
    fun `a voice while an input is opened changes nothing in the end, and nobody claims anything until then`() {
        for (bridged in listOf(false, true)) for (voiceS in listOf(2.0, 6.0, 10.0)) {
            val warnings = Warnings()
            val tv = tv()
            tv.run(20.0)
            tv.showInput(bridged = bridged)
            val startMs = tv.nowMs
            tv.runWithVoice(voiceS + 8, voiceS) {
                if (bridged) assertFalse(tv.step != 15 || warnings.isDue(tv.status, tv.nowMs), "$voiceS s")
                if (!bridged && tv.nowMs > startMs + 50) assertNotEquals(Coverage.PROTECTED, tv.status.coverage, "$voiceS s")
            }
            assertEquals(if (bridged) 15 to Coverage.PROTECTED else 12 to Coverage.BYPASSED, tv.step to tv.status.coverage, "$voiceS s")
        }
    }

    @Test
    fun `a silent player that never ends does not hide for good that an input comes through`() {
        val tv = tv()
        tv.showInput(bridged = true)
        tv.otherDb = -200.0
        tv.run(320.0) { assertEquals(15, tv.step) }
        assertEquals(Coverage.PROTECTED, tv.status.coverage)
    }

    @Test
    fun `an input is noticed as soon at a low volume`() {
        for (percent in listOf(5, 10, 20, 30)) {
            val tv = FakeTv(known, percent, 100).apply {
                soundDb = speechDb
                dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else mediaDb(it.toDouble()) }
            }
            tv.run(20.0)
            tv.showInput()
            tv.run(7.0)
            assertEquals(Coverage.BYPASSED, tv.status.coverage, "at $percent of 100")
            assertTrue(tv.step < percent, "at $percent of 100")
        }
    }

    @Test
    fun `an input that comes through the mixer is protected`() {
        val tv = tv()
        tv.showInput(bridged = true)
        tv.run(60.0) { assertEquals(15, tv.step) }
        assertEquals(Coverage.PROTECTED, tv.status.coverage)
        assertTrue(tv.status.isInput && tv.status.playing)
        tv.soundDb = speechDb + 12
        tv.run(60.0)
        assertTrue(tv.status.gainDb < -4, "${tv.status.gainDb} dB")

        // What is at the other end of the cable was still switched off.
        val silent = tv()
        silent.showInput(FakeTv.NOTHING_DB, bridged = true)
        silent.run(30.0)
        assertEquals(12, silent.step, "nobody can know that yet")
        silent.soundDb = speechDb
        silent.run(5.0)
        assertEquals(Coverage.PROTECTED, silent.status.coverage)
        assertEquals(15, silent.step)
    }

    @Test
    fun `an input that comes through the mixer is as loud as an app that plays the same`() {
        fun played(asInput: Boolean) = buildList {
            val tv = tv()
            tv.run(60.0)
            if (asInput) tv.showInput(speechDb + 12, bridged = true) else tv.open("tv", speechDb + 12)
            tv.run(20.0) { add(tv.roomDb(speechDb + 12)) }
        }
        played(asInput = false).zip(played(asInput = true)).forEachIndexed { i, (app, input) -> assertEquals(app, input, 0.5, "after ${i * 50} ms") }
    }

    @Test
    fun `when an input that came through the mixer goes silent, that is no reason to warn`() {
        val warnings = Warnings()
        val tv = tv()
        tv.showInput(bridged = true)
        tv.run(20.0)
        repeat(5) {
            tv.soundDb = FakeTv.NOTHING_DB
            tv.run(30.0) { assertFalse(tv.step != 15 || warnings.isDue(tv.status, tv.nowMs), "silence $it") }
            tv.soundDb = speechDb
            tv.run(10.0)
        }
        // The next one may go another way.
        tv.open("film")
        tv.run(10.0)
        tv.showInput()
        tv.run(7.0)
        assertEquals(12, tv.step)
    }

    @Test
    fun `an input that comes through the mixer does not vouch for what its app plays itself`() {
        val tv = tv()
        tv.showInput(bridged = true)
        tv.run(300.0)
        tv.open("tv")
        tv.bypasses = true
        tv.run(10.0)
        assertEquals(Coverage.BYPASSED, tv.status.coverage)
        assertFalse(tv.status.isDoubtful)
    }

    @Test
    fun `a sound check of an input says nothing about what its app plays itself, nor the other way round`() {
        // Nobody can see here how loud the TV is, so only the check tells.
        fun checked(isInput: Boolean, wentQuiet: Boolean) = tv { refusesMeter = true }.apply {
            if (isInput) showInput() else open("tv")
            run(5.0)
            engine.startSoundCheck("tv", nowMs)
            while (status.check != CheckStep.ASK) run(0.05)
            // Whoever answers has left it.
            open("accessibilitv", db = null)
            run(0.2)
            engine.answerSoundCheck(wentQuiet)
        }
        val past = checked(isInput = true, wentQuiet = false)
        past.showInput()
        past.run(5.0)
        assertEquals(12 to Coverage.BYPASSED, past.step to past.status.coverage)
        past.open("tv")
        past.run(5.0)
        assertEquals(15 to Coverage.LIMITER_ONLY, past.step to past.status.coverage)
        assertEquals(listOf(null, false), listOf(false, true).map { past.saved.goesThrough("tv", "HDMI", it) })
        assertNull(past.saved.without("tv").goesThrough("tv", "HDMI", isInput = true))

        val held = checked(isInput = false, wentQuiet = true)
        for (isInput in listOf(true, false)) {
            if (isInput) held.showInput() else held.open("tv")
            held.run(5.0)
            assertEquals(!isInput, held.status.isConfirmed, "input: $isInput")
        }
    }

    /** [FakeTv] makes sure that no effect is replaced while its sound can be heard. */
    @Test
    fun `an input that comes through the mixer is silent while the effect is replaced, also before it counts and in standby`() {
        for (awake in listOf(true, false)) {
            val tv = tv()
            tv.run(20.0)
            tv.showInput(bridged = true)
            tv.awake = awake
            tv.run(0.5)
            val before = tv.builds
            tv.output = "Bluetooth"
            tv.run(1.4)
            assertEquals(listOf(before + 1, 1), listOf(tv.builds, tv.timesMuted), "awake: $awake")
        }
    }

    @Test
    fun `nothing is tried out while an input is shown`() {
        val tv = tv(GuardMemory()) { open("home", db = null) }
        tv.showInput()
        tv.run(1.0)
        val before = tv.timesSet
        tv.run(600.0) { assertNull(tv.toneDb) }
        assertEquals(before + 1, tv.timesSet, "the TV was only turned down")

        // Somebody opens it just before a check would run.
        val checkedMs = tv(GuardMemory()) { open("home", db = null) }.run {
            while (toneDb == null) run(0.05)
            nowMs
        }
        for (earlyMs in 50L..1_500L step 50) {
            val home = tv(GuardMemory()) { open("home", db = null) }
            home.run((checkedMs - earlyMs) / 1000.0)
            val timesSet = home.timesSet
            home.showInput()
            home.run(2.0) { assertNull(home.toneDb, "$earlyMs ms before") }
            assertEquals(timesSet, home.timesSet, "$earlyMs ms before")
        }

        // Or while one runs.
        for (partMs in 50L..3_000L step 250) {
            val home = tv(GuardMemory()) { open("home", db = null) }
            while (home.toneDb == null) home.run(0.05)
            home.run(partMs / 1000.0)
            home.showInput()
            home.run(0.1)
            assertNull(home.toneDb, "after $partMs ms")
            home.run(0.5)
            assertEquals(15, home.step, "after $partMs ms")
            home.run(60.0) { assertNull(home.toneDb) }
            home.open("home", db = null)
            home.run(60.0)
            assertEquals(true, home.saved.outputs["HDMI"]?.heard, "it is made up for later")
            assertEquals(15, home.step)
        }
    }

    @Test
    fun `what was held for a film is not added to an input, also when it is opened right after the last key`() {
        for (afterS in listOf(0.3, 0.6, 1.0, 1.5, 2.0, 10.0)) {
            val tv = tv(chosenStep = 8)
            tv.soundDb = speechDb + 12
            tv.run(600.0)
            tv.soundDb = speechDb
            tv.run(4.0)
            repeat(4) {
                tv.run(0.3)
                tv.pressUp()
            }
            tv.run(afterS)
            assertEquals(12, tv.step, "somebody has made up for most of the 12 dB")
            val before = tv.roomDb(speechDb)
            tv.showInput()
            tv.run(2.5)
            assertEquals(8, tv.step, "$afterS s: the number from before, without waiting for a pause")
            tv.run(10.0)
            assertEquals(5, tv.step, "$afterS s")
            tv.open("film")
            tv.run(10.0)
            assertEquals(before, tv.roomDb(speechDb), 0.3, "$afterS s")
        }
    }

    @Test
    fun `in standby nothing happens, and after it the input counts again`() {
        val tv = tv()
        tv.showInput()
        tv.awake = false
        tv.run(600.0) { assertEquals(15, tv.step) }
        assertFalse(tv.status.isUnprotected)
        tv.awake = true
        tv.run(7.0)
        assertEquals(12, tv.step)
        tv.awake = false
        tv.run(600.0) { assertEquals(12, tv.step) }
        tv.awake = true
        tv.run(60.0) { assertEquals(12, tv.step) }
    }

    @Test
    fun `a muted TV stays muted`() {
        val tv = tv()
        tv.pressMute()
        tv.showInput()
        tv.run(60.0) { assertTrue(tv.muted) }
        assertEquals(0, tv.timesSet)
        tv.pressMute()
        tv.run(8.0)
        assertEquals(12, tv.step)
    }

    @Test
    fun `whoever mutes the advertisements of a channel finds their volume again afterwards, however low it was`() {
        for (chosenStep in 1..FakeTv.LOUDEST_STEP) {
            val tv = tv(chosenStep = chosenStep)
            tv.showInput()
            tv.run(20.0)
            tv.pressMute()
            tv.run(60.0) { assertTrue(tv.muted) }
            tv.pressMute()
            tv.run(20.0)
            tv.open("film")
            tv.run(3.0)
            assertEquals(chosenStep, tv.step)
        }
    }

    @Test
    fun `whoever turns an input back up is left alone for the day, also when the TV was turned down for a film before it`() {
        for (filmGoesPast in listOf(false, true)) {
            val tv = tv { bypasses = filmGoesPast }
            tv.run(20.0)
            tv.showInput()
            tv.run(20.0)
            tv.choose(16)
            tv.run(600.0) { assertEquals(16, tv.step) }
            tv.open("home", db = null)
            tv.run(60.0)
            tv.showInput()
            tv.run(600.0) { assertEquals(16, tv.step) }
            tv.nowMs += 12 * 3_600_000
            tv.run(10.0)
            assertTrue(tv.step < 16)
        }
    }

    @Test
    fun `from a film that goes past the guard to an input and back, the TV stays turned down`() {
        val tv = tv { bypasses = true }
        tv.run(20.0)
        repeat(3) {
            tv.showInput()
            tv.run(30.0) { assertEquals(12, tv.step, "input $it") }
            tv.open("film")
            tv.bypasses = true
            tv.run(30.0) { assertEquals(12, tv.step, "film $it") }
        }
        tv.open("home", db = null)
        tv.run(3.0)
        assertEquals(15, tv.step)
    }

    @Test
    fun `a guard that starts again while an input is shown leaves the TV turned down`() {
        for (app in listOf("tv", "home")) for (lateS in listOf(0.0, 0.05, 0.5, 0.9)) {
            val tv = tv()
            tv.showInput()
            tv.run(20.0)
            tv.restartGuard()
            // Until Android has answered, there is only an app.
            tv.open(app, db = null)
            tv.run(lateS) { assertEquals(12, tv.step, "$app, $lateS s") }
            tv.showInput()
            tv.run(20.0) { assertEquals(12, tv.step, "$app, $lateS s") }
            tv.open("film")
            tv.run(3.0)
            assertEquals(15, tv.step)
            assertNull(assertNotNull(tv.saved).loweredVolumes["HDMI"])
        }
    }

    @Test
    fun `a TV that does not turn its inputs down for an app is left alone after one try`() {
        val tv = tv { volumePlace = VolumePlace.ELSEWHERE }
        tv.showInput()
        tv.run(600.0)
        assertEquals(1, tv.timesSet)
        assertFalse(tv.status.volumeLowered)
        assertEquals(Coverage.BYPASSED, tv.status.coverage)
    }
}
