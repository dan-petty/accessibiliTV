package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.guard.Learned
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KnownSoundsTest {
    @TempDir
    lateinit var folder: File

    private var day = 400L

    /** What a guard knows that starts now. */
    private fun known() = KnownSounds(folder, keepDays = 1_000, today = { day }) { what, e -> throw AssertionError(what, e) }

    private fun signs(shrunk: Int, grown: Int = shrunk) = Signs(LongArray(shrunk), LongArray(grown))

    private fun sound(heardOn: Long = 400, opening: Int = KnownSound.OPENING * BANDS, signs: Signs = signs(60), steps: Int = 240) =
        KnownSound(ByteArray(opening), signs, ByteArray(steps), heardOn)

    @Test
    fun `when there is no room for another sound, the one that was not heard for the longest time goes`() {
        val sounds = known()
        for (day in 1L..302L) sounds.keep(sound(heardOn = day))
        assertEquals((3L..302L).toSet(), sounds.all.map { it.heardOn }.toSet())
        assertEquals(300, folder.list()?.size)
    }

    @Test
    fun `on a day with many sounds, one that was heard again stays longer than one that was not`() {
        val sounds = known()
        val many = List(301) { sound() }
        many.take(300).forEach(sounds::keep)
        sounds.heard(many[0])
        sounds.keep(many[300])
        assertEquals(many.toSet() - many[1], sounds.all)
    }

    @Test
    fun `a guard that goes on for years forgets old sounds without starting again`() {
        val sounds = known()
        sounds.keep(sound())
        day += 1_001
        sounds.keep(sound(heardOn = day))
        assertEquals(listOf(day), sounds.all.map { it.heardOn })
    }

    @Test
    fun `a sound is forgotten after it was not loud three times in a row, whether the guard has started again or not`() {
        fun judge(vararg came: Boolean) = came.forEach { known().run { judge(all.single(), it) } }
        known().keep(sound())
        judge(false, false, true, false, false)
        assertEquals(1, known().all.size)
        judge(false)
        assertEquals(0, known().all.size)
    }

    @Test
    fun `the guard trusts every sound when seven in ten of the latest twenty predictions have come true`() {
        val sounds = known()
        val (known, new) = List(2) { sound() }.onEach(sounds::keep)
        repeat(7) { listOf(true, true, false).forEach { sounds.judge(known, it) } }
        sounds.judge(known, came = true)
        assertEquals(Learned(2, expected = 20, came = 13, trusted = 0), sounds.sumUp())
        sounds.judge(known, came = true)
        assertEquals(Learned(2, expected = 20, came = 14, trusted = 2), sounds.sumUp())
        assertTrue(sounds.trusts(new))
    }

    @Test
    fun `a sound that came as expected three times in a row is trusted, whatever became of others`() {
        val sounds = known()
        val (right, wrong) = List(2) { sound() }.onEach(sounds::keep)
        repeat(2) { sounds.judge(wrong, came = false) }
        repeat(2) { sounds.judge(right, came = true) }
        assertEquals(Learned(2, expected = 4, came = 2, trusted = 0), sounds.sumUp())
        sounds.judge(right, came = true)
        assertEquals(Learned(2, expected = 5, came = 3, trusted = 1), sounds.sumUp())
        assertEquals(listOf(true, false), listOf(right, wrong).map(sounds::trusts))
        assertEquals(1, known().sumUp().trusted, "it is still trusted after a restart")
        sounds.judge(right, came = false)
        assertFalse(sounds.trusts(right), "until it does not come")
    }

    @Test
    fun `a file whose parts do not fit together is deleted`() {
        for (odd in listOf(sound(steps = 239), sound(opening = 17), sound(signs = signs(60, 59)), sound(signs = signs(20), steps = 80))) {
            known().keep(odd)
            assertEquals(0, known().all.size)
        }
        assertEquals(listOf(), folder.list()?.toList())
    }

    @Test
    fun `a file that cannot be read costs only the sound in it`() {
        known().keep(sound())
        // On Linux, reading this ends with the same error as on a worn-out memory chip.
        Files.createSymbolicLink(folder.toPath().resolve("2.json"), Path("/proc/self/mem"))
        assertEquals(1, known().all.size)
        assertEquals(listOf("1.json"), folder.list()?.toList())
    }
}
