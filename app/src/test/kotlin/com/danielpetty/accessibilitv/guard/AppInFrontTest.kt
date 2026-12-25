package com.danielpetty.accessibilitv.guard

import android.app.Activity
import android.app.Dialog
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppInFrontTest {
    private val context = RuntimeEnvironment.getApplication()

    /** What Android says about a new window of this app. [fill] writes into it what Android writes for a window of that kind. */
    private fun opens(app: String?, fill: (AccessibilityEvent) -> Unit = { it.isFullScreen = true }): String? {
        val event = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        fill(event)
        event.packageName = app
        return context.appInFront(event)
    }

    @Test
    fun `only the screen of an app is an app in front`() {
        val screen = Robolectric.buildActivity(Activity::class.java).get()
        assertEquals("films", opens("films") { screen.dispatchPopulateAccessibilityEvent(it) })
        val question = Dialog(screen).apply { setContentView(View(screen)) }
        assertNull("a small window", opens("maker") { question.dispatchPopulateAccessibilityEvent(it) })
        assertNull("a volume bar that a service puts on the screen", opens("maker") { View(context).dispatchPopulateAccessibilityEvent(it) })
    }

    @Test
    fun `some windows never count`() {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, "keys/.Service")
        for (app in listOf("keys", "android", "com.android.systemui", "com.android.tv.settings", context.packageName, null)) assertNull(opens(app))
        assertEquals("films", opens("films"))
    }
}
