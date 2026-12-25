package com.danielpetty.accessibilitv.guard

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Looper
import com.danielpetty.accessibilitv.home.KeeperService
import com.danielpetty.accessibilitv.home.StartReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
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
class HomeLinkTest {
    private val context = RuntimeEnvironment.getApplication()
    private val keeper = ComponentName(context, KeeperService::class.java)

    /** Android, with everybody who has asked for the rest of the app and still waits for it. */
    private val android = object : ContextWrapper(context) {
        val waiting = mutableListOf<ServiceConnection>()
        var timesAsked = 0

        override fun bindService(service: Intent, connection: ServiceConnection, flags: Int): Boolean {
            waiting += connection
            timesAsked++
            return true
        }

        override fun unbindService(connection: ServiceConnection) {
            assertTrue(waiting.remove(connection))
        }
    }
    private val link = HomeLink(android) {}

    private fun arrives() = android.waiting.single().onServiceConnected(keeper, Binder())

    /** Android says it in two ways when it has given up. */
    private fun dies(forGood: Boolean = false) {
        android.waiting.single().onServiceDisconnected(keeper)
        if (forGood) android.waiting.single().onBindingDied(keeper)
    }

    private fun secondsLater(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    @Before
    fun `the guard has reached the rest of the app`() {
        link.open()
        arrives()
    }

    @Test
    fun `Android itself brings the rest of the app back`() {
        dies()
        secondsLater(1)
        arrives()
        secondsLater(3_600)
        assertEquals(1, android.timesAsked)
    }

    @Test
    fun `when Android wants to wait, the guard asks anew, but not all the time`() {
        secondsLater(400)
        for ((times, seconds) in listOf(5L, 10L, 20L, 40L, 80L, 160L, 320L, 600L, 600L).withIndex()) {
            dies(forGood = times % 2 == 0)
            secondsLater(seconds - 1)
            assertEquals(times + 1, android.timesAsked)
            secondsLater(1)
            assertEquals(times + 2, android.timesAsked)
            arrives()
        }
        secondsLater(400)
        dies()
        secondsLater(5)
        assertEquals("it was well in between", 11, android.timesAsked)
    }

    @Test
    fun `a guard that is switched off asks for nothing any more`() {
        dies()
        link.close()
        secondsLater(3_600)
        assertEquals(1, android.timesAsked)
        assertEquals(emptyList<ServiceConnection>(), android.waiting)
    }

    @Test
    fun `the first part of the app that Android starts again has the app look after the guard`() {
        fun looksAfter(seconds: Long, why: String) {
            val listener = Robolectric.buildService(SessionListener::class.java).create().get()
            shadowOf(context).clearBroadcastIntents()
            listener.onListenerConnected()
            secondsLater(seconds - 1)
            assertEquals(why, emptyList<Intent>(), shadowOf(context).broadcastIntents)
            secondsLater(1)
            val look = shadowOf(context).broadcastIntents.single()
            assertEquals(ComponentName(context, StartReceiver::class.java), look.component)
            assertEquals("like the one of the alarm", null, look.action)
        }
        looksAfter(25, "the TV has just started")
        ShadowSystemClock.advanceBy(Duration.ofMinutes(4))
        looksAfter(5, "mostly, the guard comes back by itself")
    }
}
