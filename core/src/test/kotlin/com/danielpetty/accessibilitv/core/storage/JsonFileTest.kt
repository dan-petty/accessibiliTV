package com.danielpetty.accessibilitv.core.storage

import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Strength
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JsonFileTest {
    @TempDir
    lateinit var folder: File

    private fun settingsFile() = JsonFile(File(folder, "data/settings.json"), Settings.serializer()) { Settings() }

    @Test
    fun `what is written can be read by someone else`() {
        val chosen = Settings().let { it.copy(protection = it.protection.copy(strength = Strength.STRONG)) }
        settingsFile().write(chosen)
        assertEquals(chosen, settingsFile().read())
        assertEquals(listOf("settings.json"), File(folder, "data").list()!!.toList())
    }

    @Test
    fun `a missing, empty or damaged file means the defaults, with protection on`() {
        assertEquals(Settings(), settingsFile().read())
        File(folder, "data").mkdirs()
        for (damaged in listOf("", "\u0000\u0000\u0000", "{\"protection\":", "[]", "null", "{\"protection\":{\"enabled\":\"maybe\"}}")) {
            File(folder, "data/settings.json").writeText(damaged)
            assertEquals(Settings(), settingsFile().read(), damaged)
            assertTrue(settingsFile().read().protection.enabled)
        }
    }

    @Test
    fun `a file on a worn chip counts as missing`() {
        // It can be opened, but reading it fails.
        assertEquals(Settings(), JsonFile(File("/proc/self/mem"), Settings.serializer()) { Settings() }.read())
    }

    @Test
    fun `whoever looks at the stamp notices every change, even where time is counted in whole seconds`() {
        val file = settingsFile()
        val seconds = List(5) { file.write(Settings()).let { file.stamp / 1_000 } }
        assertEquals(seconds.distinct(), seconds)
    }

    @Test
    fun `files from other versions of the app can be read`() {
        File(folder, "data").mkdirs()
        File(folder, "data/settings.json").writeText("""{"protection":{"strength":"EVEN_STRONGER","extraCareDb":3.0},"something":{"new":true}}""")
        assertEquals(Settings().let { it.copy(protection = it.protection.copy(extraCareDb = 3.0)) }, settingsFile().read())
    }
}
