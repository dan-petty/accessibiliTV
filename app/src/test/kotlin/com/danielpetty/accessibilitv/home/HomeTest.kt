package com.danielpetty.accessibilitv.home

import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Strength
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.Security

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeTest {
    private val context = RuntimeEnvironment.getApplication()
    private val home = context.home

    private fun choose(strength: Strength) = home.change { it.copy(protection = it.protection.copy(strength = strength)) }

    private fun waitUntil(isUnsaved: Boolean) = runBlocking { withTimeout(20_000) { home.isUnsaved.first { it == isUnsaved } } }

    @Test
    fun `a TV without a safe place keeps no key, but can still forget everything`() = runBlocking {
        Security.removeProvider("AndroidKeyStore")
        val file = File(context.filesDir, "keys")
        file.writeText("from another key store")
        assertFalse(home.changeKeys { it.with(claude = "sk-ant-key") })
        assertTrue("whatever was there stays", file.exists())
        assertTrue(home.forgetComputer())
        assertFalse(file.exists())
    }

    @Test
    fun `a change that cannot be saved is told, and saved as soon as that works`() {
        // It takes the place of the new version of the file, as if there were no room for that.
        val obstacle = File(context.filesDir, "settings.json.new")
        assertTrue(obstacle.mkdir())
        choose(Strength.STRONG)
        waitUntil(isUnsaved = true)
        assertEquals(Settings(), home.files.settings.read())

        assertTrue(obstacle.delete())
        choose(Strength.GENTLE)
        waitUntil(isUnsaved = false)
        assertEquals(home.settings.value, home.files.settings.read())
        assertEquals(Strength.GENTLE, home.files.settings.read().protection.strength)
    }
}
