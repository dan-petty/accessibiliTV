package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

class CarefulVolumeTest {
    /** One mute for everything, and a step for each output. [output] is what apps find out, and sound goes to [inUse]. */
    private class Android : MediaVolume {
        val steps = mutableMapOf("TV" to 10, "Headphones" to 4)
        var muted = false
        var staysMuted = false
        var refuses = false
        var inUse = "TV"
        override var output = "TV"
        var saysSo = true
        var questions = 0
        override val isMoving get() = (saysSo && output != inUse).also { questions++ }
        override val step get() = if (muted) 0 else steps.getValue(inUse)
        override fun dbOf(step: Int) = (step - 15) * 2.0
        override fun dbAnyway(step: Int) = 0.0
        override fun othersDb() = 0.0
        override fun set(step: Int) {
            if (refuses || muted && staysMuted) return
            steps[inUse] = step
            muted = step == 0
        }

        fun moveTo(output: String) {
            inUse = output
            this.output = output
        }
    }

    private val android = Android()
    private var owed = OwedSound()
    private val volume = CarefulVolume(android, remember = { owed = it }, sleep = {})
    private var nowMs = 0L

    private fun look(afterMs: Long = 50): Int {
        nowMs += afterMs
        return volume.look(android.output, nowMs)
    }

    /** Long enough for a new step to be certain, also when the sound has to come back first. */
    private fun lookOften() = repeat(15) { look() }

    @Test
    fun `a new step only counts once it has stayed for a while`() {
        assertTrue(volume.isCertain, "nothing can have moved before the first look")
        assertEquals(10, look())
        android.steps["TV"] = 7
        repeat(5) {
            assertEquals(7, look())
            assertFalse(volume.isCertain)
            volume.set(5)
            assertEquals(7, android.step, "whoever decided on 5 did not know about 7 yet")
        }
        look()
        assertTrue(volume.isCertain)
        volume.set(5)
        assertEquals(5, android.step)
    }

    /** So whoever wanted it can tell at once that it has not worked. */
    @Test
    fun `a TV that does not take a new step is certain to have the old one`() {
        android.refuses = true
        volume.set(5)
        assertEquals(10, volume.step)
        assertTrue(volume.isCertain)
    }

    @Test
    fun `a new step does not count for an output that sound has just left, however slow the TV is`() {
        look()
        android.inUse = "Headphones"
        repeat(50) {
            assertEquals(4, look())
            assertFalse(volume.isCertain)
        }
        android.output = "Headphones"
        repeat(6) { look() }
        assertTrue(volume.isCertain)
        android.moveTo("TV")
        look()
        assertTrue(volume.isCertain, "its step is still 10")
    }

    /** Even if it was too short for the new step to be certain. */
    @Test
    fun `whoever turns the TV down just before sound leaves it finds it like that after a moment of silence`() {
        for (isNameLate in listOf(false, true)) for ((steps, expected) in listOf(listOf(3) to 3, listOf(3, 7) to 7, emptyList<Int>() to 10, listOf(12) to 10)) {
            android.steps["TV"] = 10
            android.moveTo("TV")
            lookOften()
            for (step in steps) {
                android.steps["TV"] = step
                look()
            }
            if (isNameLate) {
                android.inUse = "Headphones"
                lookOften()
            }
            android.moveTo("Headphones")
            lookOften()
            volume.quietly {
                assertTrue(android.muted)
                android.moveTo("TV")
            }
            lookOften()
            assertEquals(expected, android.step, "chosen: $steps, name late: $isNameLate")
        }
    }

    @Test
    fun `whoever turns the TV down finds it like that also when the name of the headphones comes before their step`() {
        lookOften()
        android.steps["TV"] = 3
        look()
        android.output = "Headphones"
        android.saysSo = false
        look()
        android.moveTo("Headphones")
        lookOften()
        volume.quietly { android.moveTo("TV") }
        lookOften()
        assertEquals(3, android.step)
    }

    @Test
    fun `whoever turns the TV down just before sound leaves it has not turned the headphones down`() {
        android.moveTo("Headphones")
        lookOften()
        android.moveTo("TV")
        lookOften()
        for (step in listOf(2, 3)) {
            android.steps["TV"] = step
            look()
        }
        // They are only there for a moment.
        android.moveTo("Headphones")
        look()
        android.moveTo("TV")
        lookOften()
        volume.quietly { android.moveTo("Headphones") }
        lookOften()
        assertEquals(4, android.step)
    }

    @Test
    fun `whoever presses a key on headphones before Android names them has not turned the TV down`() {
        look()
        android.inUse = "Headphones"
        look()
        android.steps["Headphones"] = 5
        look()
        android.output = "Headphones"
        lookOften()
        volume.quietly { android.moveTo("TV") }
        lookOften()
        assertEquals(mapOf("TV" to 10, "Headphones" to 0), android.steps)
    }

    @Test
    fun `whoever goes down and straight back up has the step of before`() {
        look()
        android.steps["TV"] = 3
        look()
        android.steps["TV"] = 10
        lookOften()
        android.moveTo("Headphones")
        lookOften()
        volume.quietly { android.moveTo("TV") }
        lookOften()
        assertEquals(10, android.step)
    }

    @Test
    fun `a step that has not changed together with the name may still be that of the old output`() {
        android.steps["Headphones"] = 10
        android.moveTo("Headphones")
        lookOften()
        assertTrue(volume.isCertain)
        // Android does not always say that sound is moving.
        android.saysSo = false
        android.output = "TV"
        repeat(5) {
            look()
            assertFalse(volume.set(12))
        }
        android.inUse = "TV"
        look()
        assertTrue(volume.set(12))
        assertEquals(mapOf("TV" to 12, "Headphones" to 10), android.steps)
    }

    @Test
    fun `whoever starts while sound leaves the headphones does not take the step of the TV for theirs`() {
        android.output = "Headphones"
        val volume = CarefulVolume(android, remember = { owed = it }, sleep = {})
        assertFalse(volume.isCertain)
        android.output = "TV"
        for (atMs in 0L..500L step 50) volume.look(android.output, atMs)
        assertTrue(volume.isCertain)
        volume.quietly { android.moveTo("Headphones") }
        for (atMs in 550L..1_000L step 50) volume.look(android.output, atMs)
        assertTrue(android.step in 1..4, "the headphones are at ${android.step}, but were at 4")
    }

    @Test
    fun `Android is only asked whether sound moves when something has changed`() {
        lookOften()
        val before = android.questions
        lookOften()
        assertEquals(before, android.questions)
        android.steps["TV"] = 7
        lookOften()
        assertTrue(android.questions in before + 1..before + 7)
    }

    @Test
    fun `an output that has the step that it had last counts at once`() {
        look()
        android.moveTo("Headphones")
        look()
        assertFalse(volume.isCertain)
        look(afterMs = 300)
        assertTrue(volume.isCertain)
        android.moveTo("TV")
        look()
        assertTrue(volume.isCertain)
        android.moveTo("Headphones")
        look()
        assertTrue(volume.isCertain)
    }

    @Test
    fun `its own change counts at once, unless Android shows something else`() {
        look()
        volume.set(8)
        assertEquals(8, volume.step)
        assertTrue(volume.isCertain)
        // Headphones have connected since, and the name of the output says nothing about it yet.
        android.inUse = "Headphones"
        volume.set(10)
        assertEquals(mapOf("TV" to 8, "Headphones" to 4), android.steps)
        assertEquals(4, volume.step)
        assertFalse(volume.isCertain)
    }

    @Test
    fun `a key that somebody has just pressed is not overruled`() {
        look()
        android.steps["TV"] = 7
        volume.set(10)
        assertEquals(7, android.step)
    }

    @Test
    fun `a change for one output never reaches another one, even if both have the same step`() {
        android.steps["Headphones"] = 10
        for (isNameKnown in listOf(false, true)) {
            android.moveTo("TV")
            look()
            look(afterMs = 300)
            assertTrue(volume.isCertain)
            android.inUse = "Headphones"
            if (isNameKnown) android.output = "Headphones"
            volume.set(12)
            volume.quietly { assertFalse(android.muted) }
            assertEquals(mapOf("TV" to 10, "Headphones" to 10), android.steps)
            assertFalse(volume.isCertain, "it was not set")
        }
    }

    @Test
    fun `there is no silence when nobody knows what would have to come back`() {
        look()
        android.inUse = "Headphones"
        look()
        repeat(2) {
            assertFalse(volume.quietly(canWait = true) { fail("this can wait") })
            var step = 0
            assertTrue(volume.quietly { step = android.step })
            assertEquals(4, step)
            android.output = "Headphones"
            look()
        }
        look(afterMs = 300)
        assertTrue(volume.quietly(canWait = true) { assertEquals(0, android.step) })
        assertEquals(mapOf("TV" to 10, "Headphones" to 4), android.steps)
        android.muted = true
        look()
        assertTrue(volume.quietly(canWait = true) { assertEquals(0, android.step) })
        assertTrue(android.muted, "that was somebody else")
    }

    @Test
    fun `sound that moves in a moment of silence only comes back when it is clear where it goes`() {
        look()
        android.moveTo("Headphones")
        look()
        look(afterMs = 300)
        android.moveTo("TV")
        look()
        volume.quietly { android.inUse = "Headphones" }
        assertTrue(android.muted)
        repeat(3) {
            look()
            assertTrue(android.muted)
            assertEquals(mapOf("TV" to 10), owed.steps)
        }
        android.output = "Headphones"
        repeat(5) {
            assertEquals(0, look())
            assertTrue(android.muted, "0 looks the same everywhere, so this may still be the step of the TV")
        }
        assertEquals(4, look())
        android.moveTo("TV")
        assertEquals(0, look())
        assertEquals(10, look(afterMs = 300))
        assertEquals(OwedSound(), owed)
    }

    @Test
    fun `volume up on headphones that connect in a moment of silence does not give them the step of the TV`() {
        for (isNameKnown in listOf(false, true)) {
            android.moveTo("TV")
            look()
            look(afterMs = 300)
            volume.quietly {
                android.inUse = "Headphones"
                if (isNameKnown) android.output = "Headphones"
                android.set(1)
            }
            assertEquals(1, android.step)
        }
    }

    /** They have to wait for a quarter of a second, until it is certain that this 0 is their own. */
    @Test
    fun `whoever sets the volume of headphones before their step has come back never gets more than that`() {
        for (wasSilenced in listOf(false, true)) for (isNameLate in listOf(false, true)) {
            android.moveTo("Headphones")
            lookOften()
            android.set(8)
            lookOften()
            if (!wasSilenced) android.moveTo("TV")
            lookOften()
            // Either their own step goes away, or they connect while everything is muted.
            volume.quietly { android.moveTo(if (wasSilenced) "TV" else "Headphones") }
            if (wasSilenced) lookOften()
            android.inUse = "Headphones"
            if (!isNameLate) android.output = "Headphones"
            assertEquals(0, look())
            android.set(2)
            assertEquals(2, look())
            android.output = "Headphones"
            android.muted = true
            assertEquals(0, look())
            lookOften()
            assertEquals(2, android.steps["Headphones"], "silenced: $wasSilenced, name late: $isNameLate")
            assertFalse(android.muted, "what the guard has silenced always comes back")
        }
    }

    @Test
    fun `a louder step is no reason to give back more, because it may belong to another output`() {
        android.moveTo("Headphones")
        lookOften()
        volume.quietly { android.moveTo("TV") }
        lookOften()
        android.moveTo("Headphones")
        look()
        // For a moment they are gone, and Android does not say so.
        android.saysSo = false
        android.inUse = "TV"
        assertEquals(10, look())
        android.inUse = "Headphones"
        lookOften()
        assertEquals(4, android.step)
    }

    @Test
    fun `a step that comes before the name of its output says nothing about the next one`() {
        android.steps["Soundbar"] = 8
        for (output in listOf("Soundbar", "Headphones", "TV")) {
            android.moveTo(output)
            lookOften()
        }
        for (areNamed in listOf(false, true)) {
            android.inUse = "Headphones"
            assertEquals(4, look())
            if (areNamed) android.output = "Headphones" else android.moveTo("TV")
            look()
            volume.quietly { android.moveTo("Soundbar") }
            lookOften()
            assertEquals(8, android.step, "headphones that Android has named: $areNamed")
            android.moveTo("TV")
            lookOften()
            assertEquals(10, android.step)
        }
    }

    @Test
    fun `whoever has ended the silence can mute the next output at once`() {
        look()
        volume.quietly { android.moveTo("Headphones") }
        look()
        android.set(2)
        look()
        android.steps["Soundbar"] = 8
        android.moveTo("Soundbar")
        android.muted = true
        lookOften()
        assertTrue(android.muted)
    }

    /** The remote only goes up from 0, step by step. But a voice assistant sets the step that somebody names. */
    @Test
    fun `a step that somebody names in a moment of silence stays, and a few presses of a key do not`() {
        for (isSoundbar in listOf(false, true)) for (step in 1..15) {
            android.set(10)
            look()
            look(afterMs = 300)
            volume.quietly(isSoundbar = isSoundbar) { android.set(step) }
            // A soundbar says how loud it is, whatever somebody has pressed.
            val isTooLow = step < if (isSoundbar) 10 else 7
            assertEquals(if (isTooLow) 10 else step, android.step, "$step, soundbar $isSoundbar")
        }
    }

    @Test
    fun `sound that Android does not give back at once comes back later`() {
        look()
        volume.quietly { android.staysMuted = true }
        repeat(10) { assertEquals(0, look()) }
        android.staysMuted = false
        assertEquals(10, look())
        assertEquals(OwedSound(), owed)
    }

    @Test
    fun `a debt is not forgotten because of the step of another output`() {
        look()
        volume.quietly { android.moveTo("Headphones") }
        assertEquals(mapOf("TV" to 10), owed.steps)
        // The headphones went and came back within a moment, and apps only know about the first.
        android.output = "TV"
        look()
        assertEquals(mapOf("TV" to 10), owed.steps)
        android.moveTo("TV")
        look(afterMs = 300)
        assertEquals(10, android.step)
        assertFalse(android.muted)
    }
}
