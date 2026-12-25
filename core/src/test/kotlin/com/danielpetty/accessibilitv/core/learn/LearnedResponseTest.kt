package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.guard.GuardController
import com.danielpetty.accessibilitv.core.guard.Learned
import com.danielpetty.accessibilitv.core.guard.TestSounds
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LearnedResponseTest {
    @TempDir
    lateinit var folder: File
    private val beginning get() = Broadcasts.beginning
    private val normal = GuardController.SPEECH_LUFS

    private fun calm(seconds: Double) = TestSounds.speech(seconds, normal, seed = 1)

    private fun assertExpectsWhatComes(expected: Map<Double, Double>) {
        for (loud in Broadcasts.loud) {
            val early = expected.keys.filter { it in loud.start - 2..loud.start }
            assertTrue(early.min() in loud.start - 0.9..loud.start - 0.3, "loud from ${loud.start} s on, expected from ${early.min()} s on")
            val gaps = expected.keys.filter { it in early.min()..loud.endInclusive }.zipWithNext { a, b -> b - a }
            assertTrue(gaps.max() < 0.2, "expected until it is over")
        }
        val nothing = expected.keys.filter { at -> Broadcasts.loud.none { at in it.start - 0.9..it.endInclusive + 0.6 } }
        assertEquals(emptyList(), nothing, "it is not loud then")
        assertEquals(16.0, expected.values.max(), 1.0)
    }

    @Test
    fun `a sound is known once it has come twice, and nothing is kept of what came once`() {
        assertEquals(emptyList(), beginning.filesAfterFirst)
        assertEquals(listOf<Int?>(0, 1), beginning.status.take(2).map { it?.sounds })
    }

    @Test
    fun `what was loud only one of two times is not expected to be loud again`() {
        val listener = Listener(folder)
        listener.play(Broadcasts.calmBroadcast(0).mix(TestSounds.siren(1.0, normal + 18), atSecond = 20.0))
        listener.play(Broadcasts.broadcast(1))
        assertEquals(Learned(), listener.learned.status)
    }

    @Test
    fun `what was loud only once is not expected again, even when something else in it is loud each time`() {
        val once = calm(18.0).mix(TestSounds.siren(1.0, normal + 18), 5.0)
        val twice = once.mix(TestSounds.pink(1.5, normal + 15, seed = 2), 12.0)
        File(folder, "record.json").writeText("[true,true,true]")
        val listener = Listener(folder)
        listener.play(Broadcasts.around(once, 0))
        listener.play(Broadcasts.around(twice, 1))
        val expected = listener.play(Broadcasts.around(once, 2)).keys
        assertTrue(expected.isNotEmpty())
        assertEquals(emptyList(), expected.filter { it > 13 })
    }

    @Test
    fun `the guard first only watches whether loud moments come as expected`() {
        assertEquals(Learned(1, expected = 2, came = 2, trusted = 0), beginning.status[2])
        assertEquals(List(3) { emptyMap() }, beginning.expected.take(3))
    }

    @Test
    fun `after a few that came, it knows shortly before each loud moment and until it is over`() {
        assertEquals(Learned(1, expected = 6, came = 6, trusted = 1), beginning.status[4])
        assertExpectsWhatComes(beginning.expected[4])
    }

    @Test
    fun `it knows that as well when it was wrong about many other sounds`() {
        File(folder, "record.json").writeText("${List(20) { false }}")
        val listener = Listener(folder)
        val expected = (0..4).map { listener.play(Broadcasts.broadcast(it)) }
        assertEquals(List(3) { emptyMap() }, expected.take(3))
        assertExpectsWhatComes(expected[4])
        assertEquals(Learned(1, expected = 20, came = 6, trusted = 1), listener.learned.status)
    }

    @Test
    fun `it still knows after a restart`() {
        assertExpectsWhatComes(Listener(Broadcasts.knownIn(folder)).play(Broadcasts.broadcast(7)))
    }

    @Test
    fun `a sound that is not loud any more is forgotten, and the guard goes back to watching`() {
        val listener = Listener(Broadcasts.knownIn(folder))
        assertTrue(listener.play(Broadcasts.calmBroadcast(7)).isNotEmpty())
        listener.play(Broadcasts.calmBroadcast(8))
        assertEquals(Learned(0, expected = 10, came = 6), listener.learned.status)
        assertEquals(listOf("record.json"), folder.list()?.toList())
    }

    @Test
    fun `less than three seconds are enough to recognise a sound that is loud soon`() {
        val advert = calm(12.0).mix(TestSounds.siren(1.0, normal + 18), 2.8)
        File(folder, "record.json").writeText("[true,true,true]")
        val listener = Listener(folder)
        repeat(2) { listener.play(Broadcasts.around(advert, it)) }
        val expected = listener.play(Broadcasts.around(advert, 2)).keys.min()
        assertTrue(expected < 5 + 2.8 - 0.2, "expected from $expected s on")
    }

    @Test
    fun `an advertisement that is loud twice is one known sound`() {
        val advert = calm(26.0).mix(TestSounds.siren(1.0, normal + 18), 5.0).mix(TestSounds.pink(1.5, normal + 15, seed = 2), 20.0)
        val listener = Listener(folder)
        repeat(3) { listener.play(Broadcasts.around(advert, it)) }
        assertEquals(Learned(1, expected = 2, came = 2), listener.learned.status)
    }

    @Test
    fun `what was not loud the first time is still learned when it has been loud after that`() {
        val once = calm(18.0).mix(TestSounds.siren(1.0, normal + 18), 5.0)
        val twice = once.mix(TestSounds.pink(1.5, normal + 15, seed = 2), 12.0)
        File(folder, "record.json").writeText("[true,true,true]")
        val listener = Listener(folder)
        listOf(once, twice, twice).forEachIndexed { i, advert -> listener.play(Broadcasts.around(advert, i)) }
        assertTrue(listener.play(Broadcasts.around(twice, 3)).keys.any { it in 16.0..17.0 })
    }

    @Test
    fun `what is loud again and again is one loud moment`() {
        val beeps = (0 until 5).fold(calm(14.0)) { sound, i -> sound.mix(TestSounds.siren(0.4, normal + 20), 5.0 + 1.3 * i) }
        val listener = Listener(folder)
        repeat(3) { listener.play(Broadcasts.around(beeps, it)) }
        assertEquals(Learned(1, expected = 1, came = 1), listener.learned.status)
    }

    @Test
    fun `a part of a known sound that comes alone is known as well`() {
        val advert = calm(12.0).mix(TestSounds.pink(1.5, normal + 15, seed = 2), 7.0)
        val listener = Listener(folder)
        repeat(2) { listener.play(Broadcasts.around(TestSounds.pink(8.0, normal, seed = 3) + advert, it)) }
        repeat(2) { listener.play(Broadcasts.around(advert, 2 + it)) }
        assertEquals(Learned(2, expected = 1, came = 1), listener.learned.status)
    }

    @Test
    fun `an advertisement that comes right after a known one is learned as well`() {
        val other = TestSounds.speech(9.0, normal, seed = 2).mix(TestSounds.siren(1.0, normal + 18), 5.0)
        val listener = Listener(Broadcasts.knownIn(folder))
        repeat(2) { listener.play(Broadcasts.broadcast(7 + it).part(0.0, 17.0) + other + TestSounds.speech(27.0, normal, seed = 70 + it)) }
        assertEquals(2, listener.learned.status?.sounds)
    }

    @Test
    fun `changing channels in the middle of a known sound does not cost what is known about the rest of it`() {
        val advert = calm(18.0).mix(TestSounds.siren(1.0, normal + 18), 5.0).mix(TestSounds.pink(1.5, normal + 15, seed = 2), 14.0)
        val listener = Listener(folder)
        repeat(4) { listener.play(Broadcasts.around(advert, it)) }
        // It is loud on the other channel, or it was loud before and nobody expected that, because noise covered the opening.
        val loudChannel = TestSounds.speech(30.0, normal, seed = 70).mix(TestSounds.siren(1.0, normal + 18), 0.5)
        listener.play(TestSounds.speech(5.0, normal, seed = 71) + advert.part(0.0, 9.0) + loudChannel)
        listener.play(Broadcasts.around(advert.part(0.0, 9.0).mix(TestSounds.pink(3.0, normal + 6, seed = 3), 0.6), 4))
        assertTrue(listener.play(Broadcasts.around(advert, 5)).keys.any { it in 18.0..19.0 })
    }

    @Test
    fun `soon after somebody has changed channels, nothing is expected any more`() {
        val listener = Listener(Broadcasts.knownIn(folder))
        val expected = listener.play(Broadcasts.broadcast(7).part(0.0, 9.5) + TestSounds.speech(20.0, normal, seed = 70)).keys
        assertTrue(expected.isNotEmpty())
        assertTrue(expected.max() < 13, "still expected after ${expected.max()} s")
    }

    @Test
    fun `after a pause in the middle of a known sound nothing is expected any more`() {
        val listener = Listener(Broadcasts.knownIn(folder))
        val broadcast = Broadcasts.broadcast(7)
        assertTrue(listener.play(broadcast.part(0.0, 9.5)).isNotEmpty())
        // Whether there was a pause only shows when the sound goes on.
        assertEquals(emptyList(), listener.play(broadcast.part(9.5, broadcast.seconds)).keys.filter { it > 0 })
    }

    @Test
    fun `what was heard before a pause is still learned`() {
        val listener = Listener(folder)
        listener.play(Broadcasts.broadcast(0))
        listener.play(Broadcasts.broadcast(1).part(0.0, 18.0))
        listener.play(calm(1.0))
        assertEquals(1, listener.learned.status?.sounds)
    }

    @Test
    fun `other loud sounds in between do not matter, however long it goes on`() {
        val listener = Listener(folder)
        for (i in 0..2) {
            listener.play(Broadcasts.broadcast(i), pauseMs = 0)
            val other = TestSounds.speech(30.0, normal, seed = 80 + i).mix(TestSounds.pink(1.0, normal + 18, seed = 90 + i), 10.0)
            listener.play(other, pauseMs = 0)
        }
        assertEquals(beginning.status[2], listener.learned.status)
    }

    @Test
    fun `it is the same sound on another station, with noise, at another level and sample rate`() {
        val listener = Listener(Broadcasts.knownIn(folder))
        val broadcast = Broadcasts.broadcast(7).gain(-3.0)
        val noise = TestSounds.pink(broadcast.seconds, normal - 25, seed = 90)
        assertExpectsWhatComes(listener.play(broadcast.mix(noise, 0.0), sampleRate = 96_000))
    }

    @Test
    fun `when it plays much quieter than before, the guard soon stops waiting for something loud`() {
        val listener = Listener(Broadcasts.knownIn(folder))
        val expected = listener.play(Broadcasts.broadcast(7).gain(-10.0)).keys
        val start = Broadcasts.loud.first().start
        assertTrue(expected.any { it < start } && expected.max() < start + 1.4, "expected at $expected")
        assertExpectsWhatComes(listener.play(Broadcasts.broadcast(8)))
    }

    @Test
    fun `a damaged file costs only the sound in it`() {
        Broadcasts.knownIn(folder)
        File(folder, "1.json").copyTo(File(folder, "2.json")).writeText("""{"opening":[1,2""")
        File(folder, "3.json.new").writeText("{")
        File(folder, "record.json").writeText("nonsense")
        val listener = Listener(folder)
        listener.learned.work()
        assertEquals(Learned(1, trusted = 1), listener.learned.status)
        assertEquals(setOf("1.json", "record.json"), folder.list()?.toSet())
    }

    @Test
    fun `sounds that were not heard for a long time are forgotten`() {
        fun soundsAfter(days: Long): Int? {
            val listener = Listener(Broadcasts.knownIn(File(folder, "$days")), keepDays = 30, today = { 20_000 + days })
            listener.learned.work()
            return listener.learned.status?.sounds
        }
        assertEquals(1, soundsAfter(30))
        assertEquals(0, soundsAfter(31))
    }

    @Test
    fun `without time for learning the guard expects nothing, and later learning goes on`() {
        val listener = Listener(Broadcasts.knownIn(folder))
        // The advertisement has been recognised by then.
        val expected = listener.play(Broadcasts.broadcast(7)) { it !in 7.5..9.5 }
        assertEquals(emptyMap(), expected)
        assertExpectsWhatComes(listener.play(Broadcasts.broadcast(8)))
        assertEquals(emptyList(), listener.troubles)
    }

    @Test
    fun `sounds that are heard now and then are not forgotten`() {
        Broadcasts.knownIn(folder)
        val broadcast = Broadcasts.broadcast(7)
        for (day in 20_020L..20_060L step 20) {
            val listener = Listener(folder, keepDays = 30, today = { day })
            listener.play(broadcast)
            assertEquals(1, listener.learned.status?.sounds)
        }
    }

    @Test
    fun `any trouble in the middle of a known sound ends learning with one line in the log`() {
        for (trouble in listOf(IllegalStateException(), OutOfMemoryError())) {
            var today = { 20_000L }
            val listener = Listener(Broadcasts.knownIn(folder), today = { today() })
            listener.learned.work()
            today = { throw trouble }
            // The first loud part does not come, and there is trouble with writing that down.
            val expected = listener.play(Broadcasts.calmBroadcast(7)).keys
            assertTrue(expected.isNotEmpty() && expected.max() < 14, "expected at $expected")
            assertEquals(1, listener.troubles.size)
            assertNull(listener.learned.status)
        }
    }

    @Test
    fun `a TV that cannot write anything down still knows the sound until it is switched off`() {
        val listener = Listener(File(folder, "no folder").apply { writeText("") })
        repeat(2) { listener.play(Broadcasts.broadcast(it)) }
        assertEquals(1, listener.learned.status?.sounds)
        assertFalse(listener.troubles.isEmpty())
    }
}
