package com.danielpetty.accessibilitv.guard

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.HandlerThread
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.storage.AppFiles
import com.danielpetty.accessibilitv.storage.KeeperNote
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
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

    /** The rest of the app may take longer to start. */
    @Test
    fun `the guard knows what somebody has chosen without it before anybody tells it`() {
        val audio = app.getSystemService(AudioManager::class.java)
        audio.playThrough(AudioDeviceInfo.TYPE_HDMI)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 6, 0)
        files.guardMemory.write(GuardMemory(loweredVolumes = mapOf("HDMI" to LoweredVolume(from = 10, to = 6))))
        files.keeperNote.write(KeeperNote(turnedDown = mapOf("HDMI" to LoweredVolume(from = 6, to = 6, forNobody = true))))
        val steps = CountDownLatch(2)
        val loop = GuardLoop(app, files, onStatus = { steps.countDown() }, onLoud = {}, onTookOver = {})
        loop.start()
        repeat(200) {
            for (thread in Thread.getAllStackTraces().keys) if (thread is HandlerThread && thread.name == "guard") thread.looper?.let { shadowOf(it).idleFor(Duration.ofMillis(50)) }
            if (steps.count > 0) Thread.sleep(10)
        }
        assertEquals(0, steps.count)
        // Otherwise it brings back what it knows of, now at the latest.
        loop.stop()
        assertEquals(6, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }
}
