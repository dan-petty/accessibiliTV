package com.danielpetty.accessibilitv.home

import android.media.AudioManager
import android.os.Binder
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Parcel
import android.os.PowerManager
import android.os.UserManager
import com.danielpetty.accessibilitv.core.guard.GuardLoss
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.core.link.FromGuard
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.link.sendText
import com.danielpetty.accessibilitv.link.text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeeperServiceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val note = context.home.note
    private val service = Robolectric.buildService(KeeperService::class.java).create().get()
    private val keeper = Messenger(service.onBind(null))
    private var guard = PretendGuard()

    /** What the keeper sees of a guard in another process. */
    private class PretendGuard : Binder() {
        val told = CopyOnWriteArrayList<ToGuard>()
        private var heir: IBinder.DeathRecipient? = null

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface("android.os.IMessenger")
            told += ToGuard.decode(data.readTypedObject(Message.CREATOR)!!.text!!)
            return true
        }

        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
            heir = recipient
        }

        fun die() = heir!!.binderDied()
    }

    private fun say(message: FromGuard) = keeper.sendText(message.encode(), answerTo = Messenger(guard))

    /** The keeper works on a thread of its own. */
    private fun waitUntil(isSo: () -> Boolean) = repeat(100) { if (!isSo()) Thread.sleep(50) }

    private fun assertWanted(wanted: Boolean, why: String) {
        waitUntil { note.read().guardWanted == wanted }
        assertEquals(why, wanted, note.read().guardWanted)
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

    @Test
    fun `a TV that switches the guard off is turned down at once, unless somebody has changed to another profile`() {
        val audio = context.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
        shadowOf(context.getSystemService(UserManager::class.java)).setUserForeground(false)
        guardStops(isWanted = true, "a TV that has just started did that by itself")
        assertEquals("another profile has its own wishes", 10, audio.getStreamVolume(AudioManager.STREAM_MUSIC))

        shadowOf(context.getSystemService(UserManager::class.java)).setUserForeground(true)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(4))
        guardStops(isWanted = false, "somebody has switched it off")
        assertEquals("then it stays off without further consequences", 10, audio.getStreamVolume(AudioManager.STREAM_MUSIC))

        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        guardStops(isWanted = true, "nobody can do that while the TV sleeps")
        waitUntil { audio.getStreamVolume(AudioManager.STREAM_MUSIC) < 10 }
        val lowered = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        assertTrue("from 10 to $lowered", lowered in 1..9)
        assertEquals(10, note.read().turnedDown.values.single().from)
        note.update { it.copy(guardWanted = false) }
    }

    @Test
    fun `a volume that the watch has turned down goes to the guard, which brings it back`() {
        guardStops(isWanted = true, "a TV that has just started did that by itself")
        val lowered = mapOf("TV speakers" to LoweredVolume(from = 10, to = 6))
        note.update { it.copy(turnedDown = lowered, loss = GuardLoss(tries = 2, timesTold = 1)) }
        say(FromGuard.Status(GuardStatus()))
        waitUntil { guard.told.isNotEmpty() }
        assertEquals(listOf(ToGuard.TakeOver(lowered)), guard.told)
        shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(10))
        assertEquals("the guard has noted that by now", emptyMap<String, LoweredVolume>(), note.read().turnedDown)
        assertEquals("the next time, everything is tried at once again", GuardLoss(), note.read().loss)
    }

    @Test
    fun `guards that die right after they were told of the volume do not make the TV quieter each time`() {
        val audio = context.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
        fun volume() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)

        say(FromGuard.Status(GuardStatus()))
        assertWanted(true, "it runs")
        guard.die()
        waitUntil { volume() < 10 }
        val lowered = volume()
        assertTrue("from 10 to $lowered", lowered in 1..9)
        repeat(3) {
            guard = PretendGuard()
            say(FromGuard.Status(GuardStatus()))
            waitUntil { guard.told.isNotEmpty() }
            assertEquals(10, (guard.told.single() as ToGuard.TakeOver).lowered.values.single().from)
            guard.die()
            Thread.sleep(200)
            assertEquals(lowered, volume())
        }
        // Now nobody looks after the guard, so that no other test has to wait for that.
        note.update { it.copy(guardWanted = false) }
        shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(10))
        assertEquals("the next guard has to know as well", 10, note.read().turnedDown.values.single().from)
    }
}
