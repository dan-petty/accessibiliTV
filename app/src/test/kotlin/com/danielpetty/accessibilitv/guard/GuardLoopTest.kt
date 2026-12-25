package com.danielpetty.accessibilitv.guard

import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.storage.AppFiles
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuardLoopTest {
    private val app = RuntimeEnvironment.getApplication()
    private val files = AppFiles(app)

    /** The rest of the app forgets its own note then. */
    @Test
    fun `the guard says that it has taken over a volume once that is in storage`() {
        val lowered = mapOf("HDMI" to LoweredVolume(from = 10, to = 6))
        val stored = CompletableFuture<Map<String, LoweredVolume>>()
        val loop = GuardLoop(app, files, onStatus = {}, onLoud = {}, onTookOver = { stored.complete(files.guardMemory.read().loweredVolumes) })
        try {
            loop.receive(ToGuard.TakeOver(lowered))
            assertEquals(lowered, stored.get(20, TimeUnit.SECONDS))
        } finally {
            loop.stop()
        }
    }
}
