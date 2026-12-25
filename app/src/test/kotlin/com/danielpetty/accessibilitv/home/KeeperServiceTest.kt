package com.danielpetty.accessibilitv.home

import android.content.ComponentName
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Parcel
import android.os.PowerManager
import android.os.UserManager
import android.provider.Settings.Secure
import com.danielpetty.accessibilitv.core.guard.GuardLoss
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.core.guard.OutputTraits
import com.danielpetty.accessibilitv.core.guard.VolumePlace
import com.danielpetty.accessibilitv.core.link.FromGuard
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.guard.GuardService
import com.danielpetty.accessibilitv.guard.Outputs
import com.danielpetty.accessibilitv.guard.playThrough
import com.danielpetty.accessibilitv.link.sendText
import com.danielpetty.accessibilitv.link.text
import com.danielpetty.accessibilitv.storage.AppFiles
import com.danielpetty.accessibilitv.storage.KeeperNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeeperServiceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val note = context.home.note
    private val service = Robolectric.buildService(KeeperService::class.java).create().get()
    private val keeper = Messenger(service.onBind(null))
    private var guard = PretendGuard()
    private val guardName = ComponentName(context, GuardService::class.java).flattenToString()
    private val reader = "com.example.reader/.ScreenReader"

    /** What the keeper sees of a guard in another process. */
    private class PretendGuard : Binder() {
        val told = CopyOnWriteArrayList<ToGuard>()
        private var heir: IBinder.DeathRecipient? = null
        private var isDead = false

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface("android.os.IMessenger")
            told += ToGuard.decode(data.readTypedObject(Message.CREATOR)!!.text!!)
            return true
        }

        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
            if (isDead) throw DeadObjectException()
            heir = recipient
        }

        fun die() {
            isDead = true
            heir!!.binderDied()
        }
    }

    private fun say(message: FromGuard) = keeper.sendText(message.encode(), answerTo = Messenger(guard))

    /** The keeper works on a thread of its own. */
    private fun waitUntil(isSo: () -> Boolean) = repeat(100) { if (!isSo()) Thread.sleep(50) }

    @Before
    fun `the TV plays through its cable`() = audio.playThrough(AudioDeviceInfo.TYPE_HDMI)

    private fun assertWanted(wanted: Boolean, why: String) {
        waitUntil { note.read().guardWanted == wanted }
        assertEquals(why, wanted, note.read().guardWanted)
    }

    /** The accessibility services that are switched on. */
    private fun switchedOn(vararg services: String) {
        Secure.putString(context.contentResolver, Secure.ENABLED_ACCESSIBILITY_SERVICES, services.joinToString(":"))
    }

    /** The guard runs while these [services] are switched on. */
    private fun guardRunsWith(vararg services: String) {
        switchedOn(*services)
        say(FromGuard.Status(GuardStatus()))
        assertWanted(true, "it runs")
        shadowOf(service.handler.looper).idle()
    }

    /** When the guard stops, [left] are still switched on. */
    private fun guardStops(isWanted: Boolean, why: String, left: Array<String> = arrayOf("com.example.reader/com.example.reader.ScreenReader"), before: Array<String> = arrayOf(reader, guardName)) {
        guardRunsWith(*before)
        switchedOn(*left)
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
        guardStops(isWanted = true, "somebody has set up another app, whose guide replaces the whole list", left = arrayOf("com.example.films/.Keys"))
        guardStops(isWanted = true, "or empties it first", left = emptyArray())
        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        guardStops(isWanted = true, "nobody can do that while the TV sleeps")
    }

    /** In the settings of the TV, a person changes one after the other. */
    @Test
    fun `whoever changes another service first may switch the guard off all the same`() {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(4))
        for ((before, then) in listOf(arrayOf(reader, guardName) to arrayOf(guardName), arrayOf(guardName) to arrayOf(guardName, reader))) {
            guardRunsWith(*before)
            guardStops(isWanted = false, "from ${before.size} to ${then.size}", before = then, left = then.filter { it != guardName }.toTypedArray())
        }
        guardRunsWith(reader, guardName)
        guardStops(isWanted = true, "it still says something after another app has replaced the list", before = arrayOf("com.example.films/.Keys"), left = arrayOf("com.example.films/.Keys"))
        note.update { it.copy(guardWanted = false) }
    }

    /** The guide of another app may have somebody replace the list with what is left on it, and that looks the same from here. */
    @Test
    fun `the screen says that the guard is off, unless it is on again at once`() {
        fun messages(): Int {
            shadowOf(Looper.getMainLooper()).idle()
            return ShadowToast.shownToastCount()
        }
        ShadowSystemClock.advanceBy(Duration.ofMinutes(4))
        guardStops(isWanted = false, "somebody has switched it off")
        shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(3))
        assertEquals("the set-up script switches it off and on", 0, messages())
        // On a slow TV, the guard still has to start.
        switchedOn(reader, guardName)
        shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(3))
        assertEquals(0, messages())

        guardStops(isWanted = false, "somebody has switched it off")
        shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(3))
        guardRunsWith(reader, guardName)
        // Now somebody switches it off for good.
        guardStops(isWanted = false, "somebody has switched it off")
        shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(3))
        assertEquals("it was back in between, so the wait starts over", 0, messages())
        shadowOf(service.handler.looper).idleFor(Duration.ofMinutes(10))
        assertEquals("once is enough", 1, messages())
        assertEquals("Sound protection is off. Open accessibiliTV to switch it on.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `a TV that switches the guard off is turned down at once, unless somebody has changed to another profile`() {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
        shadowOf(context.getSystemService(UserManager::class.java)).setUserForeground(false)
        guardStops(isWanted = true, "a TV that has just started did that by itself")
        assertEquals("another profile has its own wishes", 10, audio.getStreamVolume(AudioManager.STREAM_MUSIC))

        shadowOf(context.getSystemService(UserManager::class.java)).setUserForeground(true)
        // The next guard is there before anybody misses it.
        say(FromGuard.Status(GuardStatus()))
        shadowOf(service.handler.looper).idle()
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
        note.update { it.copy(turnedDown = lowered) }
        say(FromGuard.Status(GuardStatus()))
        waitUntil { guard.told.isNotEmpty() }
        assertEquals(listOf(ToGuard.TakeOver(lowered)), guard.told)
        shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(10))
        assertEquals("if it died now, nobody else would know", lowered, note.read().turnedDown)
        say(FromGuard.TookOver)
        waitUntil { note.read().turnedDown.isEmpty() }
        assertEquals(emptyMap<String, LoweredVolume>(), note.read().turnedDown)
    }

    /** Its last words can still arrive then. */
    @Test
    fun `what a guard has taken over that is dead already is not taken over`() {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
        say(FromGuard.Status(GuardStatus()))
        assertWanted(true, "it runs")
        guard.die()
        waitUntil { note.read().turnedDown.isNotEmpty() }
        say(FromGuard.TookOver)
        Thread.sleep(200)
        assertEquals(10, note.read().turnedDown.values.single().from)
        note.update { it.copy(guardWanted = false) }
    }

    /** Otherwise the TV would go down and up again every few seconds for the whole evening, and nobody would be told why. */
    @Test
    fun `a guard that dies again each time is tried less and less often, like one that does not start`() {
        val loss = GuardLoss(tries = 2, triedAtMs = 5, timesTold = 1)
        note.update { it.copy(loss = loss) }
        repeat(3) {
            guard = PretendGuard()
            say(FromGuard.Status(GuardStatus()))
            assertWanted(true, "it runs")
            shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(9))
            assertEquals("should the whole app end now, that is something else", GuardLoss(), note.read().loss)
            guard.die()
            shadowOf(service.handler.looper).idle()
            assertEquals(loss, note.read().loss)
        }
        guard = PretendGuard()
        say(FromGuard.Status(GuardStatus()))
        shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(11))
        guard.die()
        shadowOf(service.handler.looper).idle()
        assertEquals("the next time, everything is tried at once again", GuardLoss(), note.read().loss)
        note.update { it.copy(guardWanted = false) }
    }

    /** Newer versions of Android stop an app in the background after ten seconds, but not while it works on a broadcast. */
    @Test
    fun `when the guard does not come back by itself, the app looks after it`() {
        fun looks() = shadowOf(context).broadcastIntents.count { it.component?.className == StartReceiver::class.java.name }
        for ((times, comesBack) in listOf(1 to false, 1 to true, 2 to false)) {
            guard = PretendGuard()
            say(FromGuard.Status(GuardStatus()))
            shadowOf(service.handler.looper).idle()
            guard.die()
            shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(3))
            if (comesBack) say(FromGuard.Status(GuardStatus()).also { guard = PretendGuard() })
            shadowOf(service.handler.looper).idleFor(Duration.ofSeconds(3))
            assertEquals(times, looks())
        }
        note.update { it.copy(guardWanted = false) }
    }

    @Test
    fun `guards that die right after they were told of the volume do not make the TV quieter each time`() {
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

    /**
     * Many TVs that end the guard end the rest of the app a moment later. But storage can be slow just then, and here whoever
     * writes the note has to wait until somebody reads it.
     */
    @Test
    fun `before the TV is turned down there is a note of it, unless that takes too long`() {
        val fresh = File(context.filesDir, "keeper.json.new")
        assertEquals(0, ProcessBuilder("mkfifo", fresh.path).start().waitFor())
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
        val from = System.nanoTime()
        val turningDown = thread { note.update { context.turnDown(it) } }
        while (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 10 && System.nanoTime() - from < 10_000_000_000) Thread.sleep(1)
        val afterMs = (System.nanoTime() - from) / 1_000_000
        assertTrue(fresh.inputStream().use { it.readBytes() }.isNotEmpty())
        turningDown.join()
        assertTrue("turned down after $afterMs ms", afterMs in 100..<10_000)
        assertTrue(fresh.delete())
        note.update { it.copy(guardWanted = true) }
        assertEquals(10, AppFiles(context).keeperNote.read().turnedDown.values.single().from)
    }

    /** Up to Android 12L, such a soundbar takes any change of the volume for one press of a key. */
    @Test
    fun `a soundbar that only knows the keys of a remote control stays where it is`() {
        val files = AppFiles(context)
        fun isTurnedDown(version: Int, type: Int, traits: OutputTraits?): Boolean {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", version)
            audio.playThrough(type)
            val name = Outputs(audio, context.contentResolver).inUse().name
            files.guardMemory.write(GuardMemory(outputs = if (traits == null) emptyMap() else mapOf(name to traits)))
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
            context.turnDown(KeeperNote())
            return audio.getStreamVolume(AudioManager.STREAM_MUSIC) < 10
        }
        try {
            val byItself = OutputTraits(VolumePlace.AFTER_EFFECT, heard = true)
            for (type in listOf(AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC)) {
                for (traits in listOf(null, OutputTraits(), byItself)) assertFalse("$type, $traits", isTurnedDown(32, type, traits))
                assertTrue("the TV turns the sound down itself", isTurnedDown(32, type, OutputTraits(VolumePlace.BEFORE_EFFECT, heard = true)))
                assertTrue("newer versions of Android press no keys", isTurnedDown(33, type, byItself))
            }
            assertTrue("an optical cable has no keys", isTurnedDown(32, AudioDeviceInfo.TYPE_LINE_DIGITAL, byItself))
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 34)
        }
    }
}
