package com.danielpetty.accessibilitv.home

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AlarmManager
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.os.UserManager
import android.provider.Settings.Secure
import android.view.accessibility.AccessibilityManager
import com.danielpetty.accessibilitv.core.guard.GuardLoss
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.guard.GuardService
import com.danielpetty.accessibilitv.guard.Outputs
import com.danielpetty.accessibilitv.guard.playThrough
import com.danielpetty.accessibilitv.storage.AppFiles
import com.danielpetty.accessibilitv.storage.KeeperNote
import com.danielpetty.accessibilitv.storage.KeptNote
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuardWatchTest {
    private val context = RuntimeEnvironment.getApplication()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val note = context.home.note
    private val watch = GuardWatch(context)
    private val guard = ComponentName(context, GuardService::class.java)
    private val switchedOn = "$OTHER:${guard.flattenToString()}"

    private val alarm get() = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.singleOrNull()
    private val job get() = context.getSystemService(JobScheduler::class.java).allPendingJobs.singleOrNull()
    private var volume
        get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        set(step) = audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
    private var list: String?
        get() = Secure.getString(context.contentResolver, Secure.ENABLED_ACCESSIBILITY_SERVICES)
        set(services) {
            Secure.putString(context.contentResolver, Secure.ENABLED_ACCESSIBILITY_SERVICES, services)
        }

    /** How many ask Android to start the guard. */
    private val asking get() = shadowOf(context).boundServiceConnections.size

    private fun allowSwitching() = shadowOf(context).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)

    /** Whether Android has the guard running, whatever the switch says. */
    private fun guardRuns(runs: Boolean) {
        val info = AccessibilityServiceInfo()
        ReflectionHelpers.callInstanceMethod<Unit>(info, "setComponentName", ClassParameter.from(ComponentName::class.java, guard))
        shadowOf(context.getSystemService(AccessibilityManager::class.java)).setEnabledAccessibilityServiceList(if (runs) listOf(info) else emptyList())
    }

    /** Whether anybody has the TV on. */
    private fun awake(isAwake: Boolean) = shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(isAwake)

    private fun minutesLater(minutes: Long) = ShadowSystemClock.advanceBy(Duration.ofMinutes(minutes))

    /** What short messages have said so far. */
    private fun messages(): Pair<Int, String?> {
        shadowOf(Looper.getMainLooper()).idle()
        return ShadowToast.shownToastCount() to ShadowToast.getTextOfLatestToast()
    }

    /** The guard has started, and Android tells those who asked for it. */
    private fun guardAnswers() = shadowOf(Looper.getMainLooper()).idle()

    /** The job works on a thread of its own. */
    private fun waitUntil(isSo: () -> Boolean) = repeat(100) { if (!isSo()) Thread.sleep(50) }

    @Before
    fun `somebody uses the app, and the guard has gone`() {
        shadowOf(context).setComponentNameAndServiceForBindService(guard, Binder())
        note.update { KeeperNote(guardWanted = true) }
        list = switchedOn
        audio.playThrough(AudioDeviceInfo.TYPE_HDMI)
        volume = 6
    }

    @Test
    fun `a guard that Android wants to start later is started now, and nobody touches its switch meanwhile`() = runTest {
        allowSwitching()
        val look = launch { watch.look() }
        for (second in 1..12) {
            advanceTimeBy(1_000)
            assertEquals("the app asks for the guard", 1, asking)
            assertEquals("after $second seconds on a slow TV", switchedOn, list)
        }
        guardRuns(true)
        guardAnswers()
        look.join()
        assertEquals("and lets go of it", 0, asking)
        assertEquals(switchedOn, list)
        assertEquals("the guard brings the volume back when it has started", 6, note.read().turnedDown.values.single().from)
    }

    @Test
    fun `a guard that Android has given up is switched off and on`() = runTest {
        allowSwitching()
        val look = launch { watch.look() }
        advanceTimeBy(500)
        guardAnswers()
        advanceTimeBy(900)
        assertEquals("Android may not have told everybody yet", switchedOn, list)
        advanceTimeBy(600)
        assertEquals("the services of other apps stay on", OTHER, list)
        advanceTimeBy(2_000)
        assertEquals(switchedOn, list)
        assertEquals(1, Secure.getInt(context.contentResolver, Secure.ACCESSIBILITY_ENABLED))
        look.join()

        // Android 10 does not start it again all the same.
        minutesLater(1)
        val before = currentTime
        watch.look()
        assertEquals("the app does not write into the settings of the TV every minute", before, currentTime)
        assertEquals(60_000L, alarm?.intervalMs)
        minutesLater(1)
        watch.look()
        assertTrue("but it does not give up", currentTime > before)
    }

    @Test
    fun `whoever opens the app or has restarted the TV does not wait for the next try`() = runTest {
        suspend fun tries(atOnce: Boolean = false): Boolean {
            val before = currentTime
            watch.look(atOnce)
            return currentTime > before
        }
        assertTrue(tries())
        assertFalse(tries())
        assertTrue(tries(atOnce = true))
        assertFalse(tries())
        val file = AppFiles(context).keeperNote
        note.update { KeptNote(file, start = it.start + 1).read() }
        assertTrue("that was before the TV started", tries())
    }

    @Test
    fun `nobody waits for ever for a guard that does not start`() = runTest {
        allowSwitching()
        val look = launch { watch.look() }
        advanceTimeBy(14_900)
        assertEquals(switchedOn, list)
        advanceTimeBy(200)
        assertEquals(OTHER, list)
        look.join()
        assertEquals(switchedOn, list)
    }

    @Test
    fun `a guard that the TV has taken off its list is put back, and gets the time that a slow TV needs`() = runTest {
        allowSwitching()
        list = OTHER
        val look = launch { watch.look() }
        advanceTimeBy(100)
        guardAnswers()
        advanceTimeBy(1_100)
        for (second in 1..12) {
            assertEquals("after $second seconds", switchedOn, list)
            advanceTimeBy(1_000)
        }
        guardRuns(true)
        guardAnswers()
        advanceTimeBy(1_100)
        assertEquals(switchedOn, list)
        assertEquals("the app has let go of it", 0, asking)
        look.join()
        assertEquals(switchedOn, list)
    }

    /** Android 11 can mistake a guard that somebody has stopped with the rest of the app for one that it has given up. */
    @Test
    fun `a guard that Android does not start although it is back on the list is switched off and on`() = runTest {
        allowSwitching()
        list = OTHER
        val look = launch { watch.look() }
        advanceTimeBy(100)
        guardAnswers()
        advanceTimeBy(1_100)
        assertEquals("it is on the list again", switchedOn, list)
        guardAnswers()
        advanceTimeBy(1_100)
        assertEquals("but Android has not started it", OTHER, list)
        advanceTimeBy(2_000)
        assertEquals(switchedOn, list)
        look.join()
        assertEquals(switchedOn, list)
    }

    @Test
    fun `when nothing helps, the TV is turned down, but only once`() = runTest {
        watch.look()
        val lowered = volume
        assertTrue("from 6 to $lowered", lowered in 1..5)
        assertEquals("the guard can undo that later", 6, AppFiles(context).keeperNote.read().turnedDown.values.single().from)
        volume = 6
        watch.look()
        assertEquals("whoever turns the TV up again means it", 6, volume)
    }

    /** Somebody may be up again at the old volume in the meantime, and by chance go back to the very step to which the app had turned the TV down. */
    @Test
    fun `whoever changes the volume while the guard is gone finds it like that when the guard is back`() = runTest {
        volume = 10
        watch.look()
        val lowered = volume
        assertTrue("from 10 to $lowered", lowered in 2..9)
        suspend fun notedAt(step: Int): LoweredVolume {
            volume = step
            repeat(3) {
                minutesLater(1)
                watch.look()
            }
            assertEquals(step, volume)
            return AppFiles(context).keeperNote.read().turnedDown.values.single()
        }
        val turnedDown = LoweredVolume(from = 10, to = lowered, forNobody = true)
        assertEquals("nobody has touched it", turnedDown, notedAt(lowered))
        assertEquals("the TV is muted", turnedDown, notedAt(0))
        assertEquals("and not any more", turnedDown, notedAt(lowered))

        // A guard has lived for a moment, and has turned the TV further down for an app that goes past it.
        val output = Outputs(audio, context.contentResolver).inUse().device
        AppFiles(context).guardMemory.write(GuardMemory(loweredVolumes = mapOf(output to LoweredVolume(from = lowered, to = lowered - 1))))
        assertEquals(turnedDown, notedAt(lowered - 1))
        AppFiles(context).guardMemory.write(GuardMemory())
        for (chosen in listOf(10, lowered, lowered - 1)) assertEquals(LoweredVolume(from = chosen, to = chosen, forNobody = true), notedAt(chosen))
    }

    /** The guard does that itself when an app goes past it. If it dies then, only its own note says so. */
    @Test
    fun `a TV that the guard has turned down before is low enough, and whoever turns it up then means it`() = runTest {
        val output = Outputs(audio, context.contentResolver).inUse().device
        AppFiles(context).guardMemory.write(GuardMemory(loweredVolumes = mapOf(output to LoweredVolume(from = 10, to = 6))))
        watch.look()
        assertEquals(6, volume)
        volume = 10
        watch.look()
        assertEquals(10, volume)
    }

    /** What the guard has noted before it died is older than that. */
    @Test
    fun `whoever goes back to the step that the guard had turned the TV down to means that as well`() = runTest {
        val output = Outputs(audio, context.contentResolver).inUse().device
        AppFiles(context).guardMemory.write(GuardMemory(loweredVolumes = mapOf(output to LoweredVolume(from = 10, to = 6))))
        watch.look()
        assertEquals("nobody has touched it", mapOf(output to LoweredVolume(from = 10, to = 6)), note.read().turnedDown)
        for (chosen in listOf(10, 6, 8, 6, 8)) {
            volume = chosen
            watch.look()
            val noted = mapOf(output to LoweredVolume(from = chosen, to = chosen, forNobody = true))
            assertEquals(noted, note.read().turnedDown)
            // The next guard has died before it has noted anything.
            repeat(3) { note.update { context.turnDown(it) } }
            assertEquals(chosen, volume)
            assertEquals(noted, note.read().turnedDown)
        }
    }

    /** The TV was turned down without a guard, and then further down by one that lived for a moment. */
    private suspend fun turnedDownTwice(): String {
        val output = Outputs(audio, context.contentResolver).inUse().device
        watch.look()
        AppFiles(context).guardMemory.write(GuardMemory(loweredVolumes = mapOf(output to LoweredVolume(from = 6, to = 2))))
        volume = 2
        return output
    }

    @Test
    fun `whoever turns the TV up after a guard that lived for a moment means it`() = runTest {
        val output = turnedDownTwice()
        watch.look()
        assertEquals("low enough", 2, volume)
        volume = 5
        watch.look()
        repeat(3) { note.update { context.turnDown(it) } }
        assertEquals(5, volume)
        assertEquals(mapOf(output to LoweredVolume(from = 5, to = 5, forNobody = true)), note.read().turnedDown)
    }

    @Test
    fun `what a guard has turned down that lived for a moment stays like that, also when somebody mutes the TV`() = runTest {
        turnedDownTwice()
        for (step in listOf(0, 2, 2, 0, 2)) {
            volume = step
            note.update { context.turnDown(it) }
            assertEquals(step, volume)
        }
        // They turn it up again, and the next guards do not even live long enough to hear of it.
        volume = 5
        note.update { context.turnDown(it) }
        val lowered = volume
        assertTrue("from 5 to $lowered", lowered in 1..4)
        repeat(3) { note.update { context.turnDown(it) } }
        assertEquals(lowered, volume)
    }

    /** Android keeps a volume for each of them. */
    @Test
    fun `each output is turned down once`() = runTest {
        watch.look()
        val lowered = volume
        assertTrue("from 6 to $lowered", lowered in 1..5)
        audio.playThrough(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        volume = 9
        watch.look()
        assertTrue("from 9 to $volume", volume in 1..8)
        volume = 9
        watch.look()
        assertEquals("somebody has turned the headphones up again", 9, volume)
        audio.playThrough(AudioDeviceInfo.TYPE_HDMI)
        volume = lowered
        watch.look()
        assertEquals(lowered, volume)
        assertEquals(setOf(6, 9), note.read().turnedDown.values.map { it.from }.toSet())
    }

    @Test
    fun `a TV that is silent in standby is turned down when it wakes up`() = runTest {
        awake(false)
        volume = 0
        for (minute in 1..240) {
            watch.look()
            assertEquals(0, volume)
            minutesLater(1)
        }
        awake(true)
        volume = 6
        watch.look()
        assertTrue("from 6 to $volume", volume in 1..5)
        assertEquals(6, note.read().turnedDown.values.single().from)
    }

    @Test
    fun `a TV that can only be heard while the app tries is turned down as well`() = runTest {
        volume = 0
        val look = launch { watch.look() }
        advanceTimeBy(1_000)
        volume = 6
        look.join()
        assertTrue("from 6 to $volume", volume in 1..5)
    }

    @Test
    fun `a TV that can be heard again is not turned down when the guard is back as well`() = runTest {
        volume = 0
        val look = launch { watch.look() }
        advanceTimeBy(1_000)
        volume = 6
        guardRuns(true)
        look.join()
        assertEquals(6, volume)
    }

    @Test
    fun `the screen says that the protection has stopped, but only to somebody who can see it`() = runTest {
        awake(false)
        watch.look()
        minutesLater(1)
        watch.look()
        awake(true)
        watch.look()
        assertEquals("nobody saw the TV sleep, and the first try since then has to work first", 0, messages().first)
        minutesLater(1)
        watch.look()
        assertEquals(1 to "Sound protection has stopped. Open accessibiliTV to switch it on.", messages())
        allowSwitching()
        repeat(60) {
            minutesLater(1)
            watch.look()
        }
        assertEquals(3 to "Sound protection has stopped. Restart the TV to get it back.", messages())
    }

    @Test
    fun `the screen says what helps`() = runTest {
        val restart = "Sound protection has stopped. Restart the TV to get it back."
        val open = "Sound protection has stopped. Open accessibiliTV to switch it on."
        suspend fun messageOn(version: Int, left: String): String? {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", version)
            ShadowToast.reset()
            note.update { KeeperNote(guardWanted = true) }
            repeat(2) {
                list = left
                watch.look()
                minutesLater(1)
            }
            return messages().second
        }
        try {
            assertEquals("Android 10 does not start a guard again that it has given up", restart, messageOn(29, switchedOn))
            assertEquals("one that is off the list only has to be switched on", open, messageOn(29, OTHER))
            assertEquals("newer versions start it when somebody switches it off and on", open, messageOn(34, switchedOn))
            allowSwitching()
            assertEquals("the app has done that already", restart, messageOn(34, switchedOn))
            assertEquals("this TV does not allow it, and only the page Set-up tells what to do", open, messageOn(34, OTHER))
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 34)
        }
    }

    @Test
    fun `nobody hears that the protection has stopped who has switched it off or looks at the app`() = runTest {
        context.home.isInView = true
        repeat(3) {
            watch.look()
            minutesLater(1)
        }
        context.home.isInView = false
        context.home.change { it.copy(protection = it.protection.copy(enabled = false)) }
        repeat(3) {
            watch.look()
            minutesLater(1)
        }
        assertEquals(0, messages().first)
    }

    @Test
    fun `a guard that runs is left alone, and nobody hears that it has stopped`() = runTest {
        allowSwitching()
        guardRuns(true)
        repeat(30) {
            watch.look()
            minutesLater(1)
        }
        assertEquals(0, messages().first)
        assertEquals(GuardLoss(), note.read().loss)
        assertEquals(switchedOn, list)
        assertEquals(6, volume)
    }

    @Test
    fun `the TV is only turned down once, even if there is no room for a note of it`() = runTest {
        assertTrue(File(context.filesDir, "keeper.json.new").mkdir())
        watch.look()
        val lowered = volume
        assertTrue("from 6 to $lowered", lowered in 1..5)
        watch.look()
        assertEquals(lowered, volume)
    }

    @Test
    fun `nobody misses the guard in another profile of the TV`() = runTest {
        allowSwitching()
        shadowOf(context.getSystemService(UserManager::class.java)).setUserForeground(false)
        list = OTHER
        watch.look()
        assertEquals(OTHER, list)
        assertEquals(6, volume)
        assertTrue("the person may still want it in this one", note.read().guardWanted)
    }

    @Test
    fun `somebody who switches the guard on in the app only has to wait if Android has given it up`() = runTest {
        allowSwitching()
        list = OTHER
        val first = launch { watch.switchOn() }
        runCurrent()
        assertEquals(switchedOn, list)
        guardRuns(true)
        guardAnswers()
        first.join()
        assertEquals(switchedOn, list)
        assertTrue("$currentTime ms", currentTime <= 1_000)

        guardRuns(false)
        val switching = launch { watch.switchOn() }
        advanceTimeBy(1_000)
        assertEquals("it may just be starting", switchedOn, list)
        guardAnswers()
        advanceTimeBy(1_500)
        assertEquals("it is on the list, but does not run", OTHER, list)
        switching.join()
        assertEquals(switchedOn, list)

        list = OTHER
        Guard.heard(GuardStatus())
        watch.switchOn()
        assertEquals("it is well", OTHER, list)
        Guard.heard(null)
    }

    @Test
    fun `a guard that the person has switched off stays off`() = runTest {
        allowSwitching()
        watch.start()
        note.update { KeeperNote(guardWanted = false) }
        list = OTHER
        watch.look()
        assertEquals(OTHER, list)
        assertEquals(6, volume)
        assertNull("nobody looks any more", alarm)
        assertNull(job)
    }

    @Test
    fun `the app looks every minute, also after the TV was off, and does not wake it for that`() {
        StartReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(AlarmManager.ELAPSED_REALTIME, alarm?.getType())
        assertEquals(60_000L, alarm?.intervalMs)
        assertTrue(job!!.isPersisted)

        // A TV that says nothing when it starts. Android has kept the job, and forgotten the alarm. After "Force stop", it has
        // forgotten the alarm as well, but can still know for a while what it was for.
        context.getSystemService(AlarmManager::class.java).cancelAll()
        assertNull(alarm)
        val service = Robolectric.buildService(GuardJob::class.java).create().get()
        assertTrue(service.onStartJob(Shadow.newInstanceOf(JobParameters::class.java)))
        waitUntil { asking == 1 }
        assertEquals("the job looks as well, because Android can hold the alarm back", 1, asking)
        assertNotNull(alarm)
        guardRuns(true)
        guardAnswers()
        waitUntil { shadowOf(service).isJobFinished }
        assertTrue(shadowOf(service).isJobFinished)
    }

    @Test
    fun `the app looks when the alarm goes off, and tries at once when somebody opens it`() {
        fun looksWhen(what: String, happens: () -> Unit) {
            guardRuns(false)
            happens()
            waitUntil { asking == 1 }
            assertEquals(what, 1, asking)
            guardRuns(true)
            guardAnswers()
            waitUntil { asking == 0 }
        }
        watch.start()
        looksWhen("the alarm goes off") {
            val pending = Shadow.newInstanceOf(BroadcastReceiver.PendingResult::class.java)
            val receiver = StartReceiver()
            ReflectionHelpers.callInstanceMethod<Unit>(receiver, "setPendingResult", ClassParameter.from(BroadcastReceiver.PendingResult::class.java, pending))
            receiver.onReceive(context, shadowOf(alarm!!.operation).savedIntent)
        }
        looksWhen("somebody opens the app") { context.home.opened() }
    }

    @Test
    fun `nobody looks before the app was set up`() {
        note.update { KeeperNote() }
        StartReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(alarm)
        assertNull(job)
    }

    /** Whoever sets up another app from a computer looks at that, and not at the TV. */
    @Test
    fun `when the TV starts, the screen says once more that the guard is off`() {
        fun start(): Pair<Int, String?> {
            ShadowToast.reset()
            StartReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
            return messages()
        }
        assertEquals("the TV starts it by itself", 0, start().first)
        note.update { KeeperNote(guardWanted = false) }
        assertEquals("it is on the list, so Android is about to start it", 0, start().first)
        list = OTHER
        assertEquals(1 to "Sound protection is off. Open accessibiliTV to switch it on.", start())
        context.home.change { it.copy(protection = it.protection.copy(enabled = false)) }
        assertEquals("somebody has switched it off in the app", 0, start().first)
    }

    private companion object {
        const val OTHER = "com.example.reader/.ScreenReader"
    }
}
