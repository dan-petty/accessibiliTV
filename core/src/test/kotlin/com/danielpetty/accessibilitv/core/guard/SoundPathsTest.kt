package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Reads reports from virtual TVs with the guard running, shortened, and changes them into what other TVs would say. */
class SoundPathsTest {
    private fun report(name: String) = assertNotNull(javaClass.getResource("/sound-paths/$name.txt")).readText()

    private val reports = mapOf("android-10-with-subtitles" to 2571, "android-11" to 1281, "android-14" to 1330)
    private val playing = report("android-14")
    private val guardPid = reports.getValue("android-14")

    /** The line about the speech that plays in [playing]. */
    private val sound = playing.lines().single { " yes   3171 " in it }

    private fun path(report: String) = soundPaths(report, guardPid).path

    /** Another output with [rows], as Android prints it. */
    private fun output(kind: String, vararg rows: String, device: String = "0x400 (AUDIO_DEVICE_OUT_HDMI)") =
        "Output thread 0xf5c23e20, name AudioOut_25, tid 1506, type 1 ($kind):\n  Output devices: $device\n  ${rows.size} Tracks of which ${rows.size} are active\n" +
            rows.joinToString("") { "$it\n" } + "  0 Effect Chains\n  Local log:\n   12-24 20:45:26.916 something\n"

    @Test
    fun `sound goes through the guard in every version of Android`() {
        for ((name, pid) in reports) {
            val paths = soundPaths(report(name), pid)
            assertEquals(SoundPaths.Way("MIXER", true, 1, volumeDb = -28.0), paths.ways.first(), name)
            assertEquals(SoundPath.GUARDED, paths.path, name)
        }
    }

    @Test
    fun `the volume is told apart from what the app has set itself`() {
        fun volumeDb(volumes: String) = soundPaths(playing.replace("  -28     0     0     0  ", " $volumes "), guardPid).volumeDb
        assertEquals(-28.0, volumeDb("  -28     0     0     0 "))
        // Headphones that turn the sound down themselves get all of it.
        assertEquals(0.0, volumeDb("    0     0     0     0 "))
        assertEquals(-28.0, volumeDb("  -40   -12   -12     0 "))
        assertEquals(-28.0, volumeDb("  -42     0     0   -14A"))
        assertEquals(-104.0, volumeDb("-1.1e+02    -6    -6     0 "))
        for (unclear in listOf(" -inf     0     0     0 ", "  nan     0     0     0 ", "  -28     0   -20     0 ", " -inf  -inf  -inf     0 ", "    ?")) {
            assertNull(volumeDb(unclear), unclear)
            assertEquals(SoundPath.GUARDED, soundPaths(playing.replace("  -28     0     0     0  ", " $unclear "), guardPid).path, unclear)
        }
    }

    @Test
    fun `two sounds only show the volume when they agree`() {
        val louder = sound.replace("  -28     0     0     0  ", "  -10     0     0     0  ")
        assertEquals(-28.0, soundPaths(playing.replace(sound, "$sound\n$sound"), guardPid).volumeDb)
        assertNull(soundPaths(playing.replace(sound, "$sound\n$louder"), guardPid).volumeDb)
    }

    @Test
    fun `older versions halve surround sound when they mix it down to two speakers`() {
        for (name in listOf("android-10-with-subtitles", "android-11")) {
            val old = report(name)
            fun isHalved(speakers: String, report: String = old, halvesSurround: Boolean = true) =
                soundPaths(report.replace(" A  0x000 00000001 00000003  48000  3 ", " A  0x000 00000001 $speakers  48000  3 "), reports.getValue(name), halvesSurround).isHalved
            for (surround in listOf("0000003F", "0000060F", "0000063F", "00000033")) {
                assertTrue(isHalved(surround), "$name, $surround")
                assertFalse(isHalved(surround, halvesSurround = false), "$name, $surround on a newer version")
                val sixSpeakers = old.replaceFirst("  Channel count: 2\n  Channel mask: 0x00000003 ", "  Channel count: 6\n  Channel mask: 0x0000003f ")
                assertFalse(isHalved(surround, sixSpeakers), "$name, $surround for six speakers")
            }
            // One speaker, two, and six channels without a word on where they belong.
            for (other in listOf("00000001", "00000003", "8000003F")) assertFalse(isHalved(other), "$name, $other")
        }
    }

    @Test
    fun `newer versions print more after the volume`() {
        val newer = playing.replace("  -28     0     0     0  000B3D40", "  -28     0     0     0          -28      false 000B3D40")
        assertEquals(-28.0, soundPaths(newer, guardPid).volumeDb)
    }

    @Test
    fun `the effect of another app is no guard`() {
        assertEquals(listOf(false, false), soundPaths(playing, guardPid = 99).ways.map { it.guarded })
        assertNull(soundPaths(playing, guardPid = 99).path)
    }

    @Test
    fun `an effect that is off or set aside is no guard`() {
        val state = "00000   003   y          y       n"
        assertEquals(SoundPath.GUARDED, path(playing))
        for (other in listOf("00000   003   y          n       n", "00000   003   y          y       y", "00025   003   y          y       n")) {
            assertEquals(false, soundPaths(playing.replace(state, other), guardPid).ways.first().guarded, other)
        }
    }

    @Test
    fun `nothing plays`() {
        assertNull(path(playing.replace(" yes   3171 ", "  no   3171 ")))
        assertNull(path("Can't find service: media.audio_flinger"))
        assertNull(path(""))
    }

    @Test
    fun `only films, songs and games count`() {
        for (other in listOf("48000  4   d  4 ", "48000  3   c  1 ", "48000  3   1  4 ")) {
            assertNull(path(playing.replace("48000  3   1  3 ", other)), other)
        }
        assertEquals(SoundPath.GUARDED, path(playing.replace("48000  3   1  3 ", "48000  3   e  4 ".replace("4 ", "0 "))))
    }

    @Test
    fun `sound that goes straight to the hardware goes past the guard`() {
        for (kind in listOf("DIRECT", "OFFLOAD", "SPATIALIZER", "BIT_PERFECT")) {
            assertEquals(SoundPath.PAST, path(output(kind, sound) + playing), kind)
            // It is enough that something else is playing as well.
            assertEquals(SoundPath.PAST, path(output(kind, sound) + playing.replace(" yes   3171 ", "  no   3171 ")), kind)
        }
    }

    @Test
    fun `sound that is written into the memory of the hardware goes past the guard`() {
        // Newer versions also print the owner of the process, and how loud the sound is.
        for (row in listOf("     1234     129      15 00000001 00000003  48000 0x000   1  2", "       1234/  10123     129      15 00000001 00000003  48000 0x000    e  0          0       false")) {
            assertEquals(SoundPath.PAST, path(output("MMAP_PLAYBACK", row) + playing), row)
        }
    }

    @Test
    fun `sound in a hurry goes past the guard on the same output`() {
        val hurried = sound.replace(Regex("^ {6}"), "    F1")
        val paths = soundPaths(playing.replace(sound, "$hurried\n$sound"), guardPid)
        assertEquals(listOf("MIXER" to 1, "FAST" to 1), paths.ways.take(2).map { it.kind to it.playing })
        assertEquals(SoundPath.PAST, paths.path)
    }

    @Test
    fun `the effect sits on another output than the sound`() {
        assertEquals(SoundPath.OTHER_MIXER, path(output("MIXER", sound) + playing))
        assertEquals(SoundPath.OTHER_MIXER, path(output("MIXER", sound) + playing.replace(" yes   3171 ", "  no   3171 ")))
    }

    @Test
    fun `sound for two outputs at once leaves it open`() {
        assertNull(path(output("DUPLICATING", sound) + playing))
    }

    @Test
    fun `a copy that nobody hears does not count`() {
        val copy = output("MIXER", sound.replace(Regex("^ {7}"), "      P"), device = "0x8000 (AUDIO_DEVICE_OUT_REMOTE_SUBMIX)")
        assertEquals(SoundPath.GUARDED, path(copy + playing))
    }

    @Test
    fun `rows with the owner of the process are read as well`() {
        val newer = playing.replace(" yes   3171      73", " yes    3171/  10135      73")
        assertEquals(SoundPath.GUARDED, path(newer))
    }

    @Test
    fun `history does not count`() {
        val history = playing.replace("  Local log:\n", "  Local log:\n   12-24 20:45:26.916 AT::add  (0xf1a3c900)    ${sound.trim()}\n")
        assertEquals(1, soundPaths(history, guardPid).ways.sumOf { it.playing })
    }
}
