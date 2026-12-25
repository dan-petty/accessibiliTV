package com.danielpetty.accessibilitv.home

import android.app.NotificationManager
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SetupTest {
    private val context = RuntimeEnvironment.getApplication()
    private val setup = Setup(context)

    /** What the TV has opened since the last time. */
    private fun opened() = generateSequence { shadowOf(context).nextStartedActivity }.map { it.action }.toList()

    private fun comeBackAfter(seconds: Double) {
        ShadowSystemClock.advanceBy(Duration.ofMillis((seconds * 1000).toLong()))
        setup.cameBack()
    }

    @Test
    fun `in place of a page that the TV announces but does not have, the first page of its settings opens`() {
        setup.changeSurround()
        assertEquals(listOf(Settings.ACTION_SOUND_SETTINGS), opened())
        comeBackAfter(0.5)
        assertEquals(listOf(Settings.ACTION_SETTINGS), opened())
        comeBackAfter(0.5)
        assertEquals("that one is there, and somebody has left it in a hurry", emptyList<String>(), opened())
        setup.changeSurround()
        assertEquals("the settings would only end once more", listOf(Settings.ACTION_SETTINGS), opened())
    }

    @Test
    fun `the app knows whether it may say on the screen that the protection has stopped`() {
        val notifications = shadowOf(context.getSystemService(NotificationManager::class.java))
        for (allowed in listOf(false, true)) {
            notifications.setNotificationsEnabled(allowed)
            assertEquals(allowed, setup.look().messages)
        }
    }

    @Test
    fun `whoever has looked at a page has seen enough of it`() {
        setup.cameBack()
        setup.openSessions()
        comeBackAfter(5.0)
        setup.openSessions()
        assertEquals(List(2) { Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS }, opened())
    }
}
