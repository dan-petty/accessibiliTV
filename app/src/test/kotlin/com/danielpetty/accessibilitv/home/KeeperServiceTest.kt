package com.danielpetty.accessibilitv.home

import android.os.Handler
import android.os.Looper
import android.os.Messenger
import android.os.PowerManager
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.link.FromGuard
import com.danielpetty.accessibilitv.link.sendText
import com.danielpetty.accessibilitv.storage.AppFiles
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeeperServiceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val keeper = Messenger(Robolectric.buildService(KeeperService::class.java).create().get().onBind(null))
    private val guard = Messenger(Handler(Looper.getMainLooper()))

    private fun say(message: FromGuard) = keeper.sendText(message.encode(), answerTo = guard)

    /** The keeper works on a thread of its own. */
    private fun assertWanted(wanted: Boolean, why: String) {
        repeat(100) { if (AppFiles(context).keeperNote.read().guardWanted != wanted) Thread.sleep(50) }
        assertEquals(why, wanted, AppFiles(context).keeperNote.read().guardWanted)
    }

    private fun guardStops(isWanted: Boolean, why: String) {
        say(FromGuard.Status(GuardStatus()))
        assertWanted(true, "it runs")
        say(FromGuard.Goodbye)
        // Whatever comes after the last word would be read later.
        Thread.sleep(if (isWanted) 300 else 0)
        assertWanted(isWanted, why)
    }

    @Test
    fun `only a person can say that the guard is not wanted`() {
        guardStops(isWanted = true, "a TV that has just started did that by itself")
        ShadowSystemClock.advanceBy(Duration.ofMinutes(4))
        guardStops(isWanted = false, "somebody has switched it off")
        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        guardStops(isWanted = true, "nobody can do that while the TV sleeps")
    }
}
