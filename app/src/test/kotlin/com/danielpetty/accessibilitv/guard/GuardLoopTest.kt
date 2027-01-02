package com.danielpetty.accessibilitv.guard

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.HandlerThread
import android.os.PowerManager
import com.danielpetty.accessibilitv.core.guard.Coverage
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.core.guard.OpenInput
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.storage.AppFiles
import com.danielpetty.accessibilitv.storage.KeeperNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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

    /** A key that is held moves the volume twenty times a second. The steps in between show that nobody has set a number at once. */
    @Test
    fun `the guard looks at every step once somebody presses a volume key, even if nothing has played for long`() {
        val audio = app.getSystemService(AudioManager::class.java)
        audio.playThrough(AudioDeviceInfo.TYPE_HDMI)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
        val looks = AtomicInteger()
        val loop = GuardLoop(app, files, onStatus = { looks.incrementAndGet() }, onLoud = {}, onTookOver = {})
        fun looksIn(seconds: Double): Int = looks.get().let { before -> pass(seconds); looks.get() - before }
        loop.start()
        try {
            assertTrue("does not look all the time while something may play", looksIn(20.0) >= 380)
            pass(50.0)
            val idle = looksIn(5.0)
            assertTrue("looks $idle times in five seconds although nothing goes on", idle in 15..25)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 9, 0)
            // Keys only repeat after 0.4 seconds.
            pass(0.4)
            val busy = looksIn(5.0)
            assertTrue("looks only $busy times in five seconds although the volume has moved", busy >= 95)
        } finally {
            loop.stop()
        }
    }

    /** Runs a guard on a TV with the volume at 12 through which no sound of its inputs comes. */
    private fun withInputs(test: (loop: GuardLoop, statuses: List<GuardStatus>, volumes: List<Int>) -> Unit) {
        val audio = app.getSystemService(AudioManager::class.java)
        audio.playThrough(AudioDeviceInfo.TYPE_HDMI)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 12, 0)
        PretendInputs.open = emptyList()
        val statuses = CopyOnWriteArrayList<GuardStatus>()
        val volumes = CopyOnWriteArrayList<Int>()
        val loop = GuardLoop(
            app, files,
            onStatus = {
                statuses += it
                audio.getStreamVolume(AudioManager.STREAM_MUSIC).let { step -> if (step != volumes.lastOrNull()) volumes += step }
            },
            onLoud = {}, onTookOver = {},
        )
        loop.start()
        try {
            pass(30.0)
            test(loop, statuses, volumes)
        } finally {
            loop.stop()
        }
    }

    private val hdmi = OpenInput("com.example.tv/.HdmiService/HW5", app = "com.example.livetv")

    @Test
    @Config(shadows = [WorkingEffect::class, SilentMeter::class, PretendInputs::class], instrumentedPackages = ["com.danielpetty.accessibilitv.guard"])
    fun `a channel or an HDMI input turns the TV down until something else is on the screen`() = withInputs { loop, statuses, volumes ->
        loop.screenChanged("com.example.menu")
        PretendInputs.open = listOf(hdmi)
        pass(10.0)
        assertEquals("com.example.menu", loop.appInFront)
        val shown = statuses.last()
        assertEquals(listOf(Coverage.BYPASSED, true, true, true, "com.example.livetv"), listOf(shown.coverage, shown.isInput, shown.playing, shown.volumeLowered, shown.app))
        assertEquals(listOf(12, 11), volumes)

        // A window on top of it changes nothing.
        loop.screenChanged(null)
        assertEquals("com.example.menu", loop.appInFront)
        pass(100.0)
        assertEquals(shown, statuses.last())
        val before = statuses.size
        pass(5.0)
        assertTrue("its sound may come through at any moment", statuses.size - before >= 95)

        PretendInputs.open = emptyList()
        loop.screenChanged("com.example.home")
        pass(3.0)
        assertEquals(listOf(12, 11, 12), volumes)
        assertEquals(listOf(false, false, "com.example.home"), statuses.last().let { listOf(it.isInput, it.playing, it.app) })
    }

    /** Since version 13, Android counts the sound of an input as music. That alone would look like an app that goes past the guard. */
    @Test
    @Config(shadows = [WorkingEffect::class, SilentMeter::class, PretendInputs::class], instrumentedPackages = ["com.danielpetty.accessibilitv.guard"])
    fun `an input that somebody opens without another screen is found at once when Android hears it`() = withInputs { _, statuses, volumes ->
        PretendInputs.open = listOf(hdmi)
        shadowOf(app.getSystemService(AudioManager::class.java)).setIsMusicActive(true)
        pass(0.5)
        assertTrue(statuses.last().isInput)
        assertFalse("the guard has no time left to put back what it still holds", statuses.last().playing)
        pass(20.0)
        assertEquals(listOf(12, 11), volumes)
        assertTrue(statuses.none { it.playing && !it.isInput })
    }

    @Test
    @Config(shadows = [WorkingEffect::class, SilentMeter::class, PretendInputs::class], instrumentedPackages = ["com.danielpetty.accessibilitv.guard"])
    fun `a film counts more than an input that stays open behind it`() = withInputs { loop, statuses, _ ->
        PretendInputs.open = listOf(hdmi)
        loop.screenChanged("com.example.menu")
        pass(10.0)
        loop.screenChanged("com.example.films")
        val film = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
        shadowOf(app.getSystemService(AudioManager::class.java)).setActivePlaybackConfigurationsFor(listOf(film), true)
        pass(1.0)
        assertEquals(listOf(false, true, "com.example.films"), statuses.last().let { listOf(it.isInput, it.playing, it.app) })
    }

    @Test
    @Config(shadows = [WorkingEffect::class, SilentMeter::class, PretendInputs::class], instrumentedPackages = ["com.danielpetty.accessibilitv.guard"])
    fun `an input that is left open in standby does not keep the TV busy`() = withInputs { loop, statuses, _ ->
        PretendInputs.open = listOf(hdmi)
        loop.screenChanged("com.example.menu")
        pass(10.0)
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        pass(70.0)
        val before = statuses.size
        pass(10.0)
        assertTrue("looks ${statuses.size - before} times in ten seconds", statuses.size - before in 5..15)
    }

    /** Lets that time pass for the guard. */
    private fun pass(seconds: Double) = repeat((seconds * 20).toInt()) {
        for (thread in Thread.getAllStackTraces().keys) if (thread is HandlerThread && thread.name == "guard") thread.looper?.let { shadowOf(it).idleFor(Duration.ofMillis(50)) }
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
