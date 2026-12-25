package com.danielpetty.accessibilitv.home

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AlarmManager
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings.Secure
import android.view.accessibility.AccessibilityManager
import com.danielpetty.accessibilitv.guard.GuardService
import com.danielpetty.accessibilitv.storage.AppFiles
import com.danielpetty.accessibilitv.storage.KeeperNote
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPendingIntent
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuardWatchTest {
    private val context = RuntimeEnvironment.getApplication()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val note = AppFiles(context).keeperNote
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

    private fun allowSwitching() = shadowOf(context).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)

    /** Whether Android has the guard running, whatever the switch says. */
    private fun guardRuns(runs: Boolean) {
        val info = AccessibilityServiceInfo()
        ReflectionHelpers.callInstanceMethod<Unit>(info, "setComponentName", ClassParameter.from(ComponentName::class.java, guard))
        shadowOf(context.getSystemService(AccessibilityManager::class.java)).setEnabledAccessibilityServiceList(if (runs) listOf(info) else emptyList())
    }

    @Before
    fun `somebody uses the app, and the guard has gone`() {
        note.write(KeeperNote(guardWanted = true))
        list = switchedOn
        volume = 6
    }

    @Test
    fun `a guard that Android wants to start later is started now`() = runTest {
        allowSwitching()
        val look = launch { watch.look() }
        advanceTimeBy(1_000)
        assertEquals("the app asks for the guard", 1, shadowOf(context).boundServiceConnections.size)
        guardRuns(true)
        look.join()
        assertEquals("and lets go of it", 0, shadowOf(context).boundServiceConnections.size)
        assertEquals("the switch stays as it is", switchedOn, list)
        assertEquals(6, volume)
    }

    @Test
    fun `a guard that Android has given up is switched off and on`() = runTest {
        allowSwitching()
        val look = launch { watch.look() }
        advanceTimeBy(4_000)
        assertEquals("the services of other apps stay on", OTHER, list)
        advanceTimeBy(2_000)
        assertEquals(switchedOn, list)
        assertEquals(1, Secure.getInt(context.contentResolver, Secure.ACCESSIBILITY_ENABLED))
        guardRuns(true)
        look.join()
        assertEquals(6, volume)
        assertEquals("if that does not last, the next time is further away", 120_000L, alarm?.intervalMs)
    }

    @Test
    fun `a guard that the TV has taken off its list is put back`() = runTest {
        allowSwitching()
        list = OTHER
        watch.look()
        assertEquals(switchedOn, list)
    }

    @Test
    fun `when nothing helps, the TV is turned down, but only once`() = runTest {
        watch.look()
        val lowered = volume
        assertTrue("from 6 to $lowered", lowered in 1..5)
        assertEquals("the guard can undo that later", 6, note.read().turnedDown.values.single().from)
        volume = 6
        watch.look()
        assertEquals("whoever turns the TV up again means it", 6, volume)
    }

    @Test
    fun `a guard that the person has switched off stays off`() = runTest {
        allowSwitching()
        watch.start()
        note.write(KeeperNote(guardWanted = false))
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

        // A TV that says nothing when it starts. Android has kept the job, and forgotten the alarm.
        context.getSystemService(AlarmManager::class.java).cancelAll()
        ShadowPendingIntent.reset()
        assertNull(alarm)
        watch.startIfForgotten()
        assertNotNull(alarm)
    }

    @Test
    fun `nobody looks before the app was set up`() {
        note.write(KeeperNote())
        StartReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(alarm)
        assertNull(job)
    }

    private companion object {
        const val OTHER = "com.example.reader/.ScreenReader"
    }
}
