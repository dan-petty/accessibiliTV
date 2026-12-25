package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.guard.Learned
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals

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
    fun `the guard acts when seven in ten of the latest twenty have come`() {
        val sounds = known()
        val sound = sound()
        repeat(20) { sounds.judge(sound, came = false) }
        repeat(13) { sounds.judge(sound, came = true) }
        assertEquals(Learned(0, expected = 20, came = 13, acts = false), sounds.sumUp())
        sounds.judge(sound, came = true)
        assertEquals(Learned(0, expected = 20, came = 14, acts = true), sounds.sumUp())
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
