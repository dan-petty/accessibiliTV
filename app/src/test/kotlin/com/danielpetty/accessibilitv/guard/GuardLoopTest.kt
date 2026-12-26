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
        files.guardMemory.write(GuardMemory(loweredVolumes = mapOf("HDMI" to LoweredVolume(from = 10, to = 6))))
        files.keeperNote.write(KeeperNote(turnedDown = mapOf("HDMI" to LoweredVolume(from = 6, to = 6, forNobody = true))))
        assertEquals(6, stepAfterGuard(6))
    }

    /** The guard had turned the TV down before it was gone. Then somebody has gone back up, and down again just before the next one starts. */
    @Test
    fun `what somebody has chosen without the guard stands, even if it is the step that the guard had chosen`() {
        files.guardMemory.write(GuardMemory(loweredVolumes = mapOf("HDMI" to LoweredVolume(from = 10, to = 6))))
        files.keeperNote.write(KeeperNote(turnedDown = mapOf("HDMI" to LoweredVolume(from = 10, to = 10, forNobody = true)), guardVersion = files.guardMemory.stamp))
        assertEquals(6, stepAfterGuard(6))
    }

    /** The rest of the app had turned the TV down. The guard came back, turned it further down, and was gone before anybody forgot the first note. */
    @Test
    fun `an older note does not count for more than what the guard has noted since then`() {
        files.keeperNote.write(KeeperNote(turnedDown = mapOf("HDMI" to LoweredVolume(from = 10, to = 6, forNobody = true)), guardVersion = files.guardMemory.stamp))
        files.guardMemory.write(GuardMemory(loweredVolumes = mapOf("HDMI" to LoweredVolume(from = 6, to = 4, forNobody = true))))
        assertEquals(10, stepAfterGuard(4))
    }

    /** Lets a guard start on a TV with the volume at [step], look twice and stop. Returns where the volume is then. */
    private fun stepAfterGuard(step: Int): Int {
        val audio = app.getSystemService(AudioManager::class.java)
        audio.playThrough(AudioDeviceInfo.TYPE_HDMI)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
        val steps = CountDownLatch(2)
        val loop = GuardLoop(app, files, onStatus = { steps.countDown() }, onLoud = {}, onTookOver = {})
        loop.start()
        repeat(200) {
            for (thread in Thread.getAllStackTraces().keys) if (thread is HandlerThread && thread.name == "guard") thread.looper?.let { shadowOf(it).idleFor(Duration.ofMillis(50)) }
            if (steps.count > 0) Thread.sleep(10)
        }
        assertEquals(0, steps.count)
        // What was turned down for nobody comes back now at the latest.
        loop.stop()
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    }
}
