package com.danielpetty.accessibilitv.storage

import com.danielpetty.accessibilitv.connect.Keys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyStore
import kotlin.experimental.xor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecretsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val secrets = Secrets(context)
    private val file = File(context.filesDir, "keys")
    private val keys = Keys(claude = "sk-ant-key", speech = "a password")

    @Test
    fun `keys come back after a restart, and nobody can read them in the file`() {
        assertTrue(secrets.write(keys))
        assertEquals(keys, Secrets(context).read())
        val text = file.readBytes().toString(Charsets.ISO_8859_1)
        listOf(keys.claude, keys.speech, "claude").forEach { assertFalse(text.contains(it)) }
    }

    @Test
    fun `the same keys never look the same twice`() {
        assertTrue(secrets.write(keys))
        val before = file.readBytes()
        assertTrue(secrets.write(keys))
        assertFalse(before.contentEquals(file.readBytes()))
    }

    @Test
    fun `when the TV has lost its own key nothing is left, and new keys can be kept again`() {
        assertTrue(secrets.write(keys))
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.run { aliases().toList().forEach(::deleteEntry) }
        assertEquals(Keys(), secrets.read())
        assertTrue(secrets.write(keys))
        assertEquals(keys, secrets.read())
    }

    @Test
    fun `a file that has been tampered with counts for nothing`() {
        assertTrue(secrets.write(keys))
        val bytes = file.readBytes()
        for (place in listOf(0, bytes.size / 2, bytes.size - 1)) {
            file.writeBytes(bytes.copyOf().also { it[place] = it[place] xor 1 })
            assertEquals(Keys(), secrets.read())
        }
        file.writeBytes(bytes.copyOf(5))
        assertEquals(Keys(), secrets.read())
    }

    @Test
    fun `nothing stays when there is no key any more`() {
        assertTrue(secrets.write(keys))
        assertTrue(secrets.write(Keys()))
        assertFalse(file.exists())
        assertEquals(Keys(), secrets.read())
    }
}
