package com.danielpetty.accessibilitv.listening

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.danielpetty.accessibilitv.core.subtitle.CaptionStatus
import com.danielpetty.accessibilitv.home.home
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AskActivityTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @Before
    fun `forget earlier answers`() = Listening.update { CaptionStatus() }

    @Test
    fun `a yes starts the service, which gets the answer`() {
        allowSound()
        val activity = ask(justSwitchedOn = true).get()
        val question = shadowOf(activity).nextStartedActivityForResult
        assertNotNull(question)
        shadowOf(activity).receiveResult(question.intent, Activity.RESULT_OK, Intent("the answer"))
        val started = shadowOf(app).nextStartedService
        assertEquals(ListeningService::class.java.name, started.component?.className)
        @Suppress("DEPRECATION")
        assertEquals("the answer", started.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.action)
        assertTrue(activity.isFinishing)
        assertTrue("nothing has been switched off", app.home.settings.value.subtitles.enabled)
    }

    @Test
    fun `a yes to something that nobody wants any more starts nothing`() {
        allowSound()
        val activity = ask(justSwitchedOn = true).get()
        app.home.change { it.copy(subtitles = it.subtitles.copy(enabled = false), learning = it.learning.copy(nameSounds = false)) }
        shadowOf(activity).receiveResult(shadowOf(activity).nextStartedActivityForResult.intent, Activity.RESULT_OK, Intent("the answer"))
        assertNull(shadowOf(app).nextStartedService)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun `a no switches subtitles off again only if they had just been switched on`() {
        allowSound()
        for (justSwitchedOn in listOf(false, true)) {
            val activity = ask(justSwitchedOn).get()
            shadowOf(activity).receiveResult(shadowOf(activity).nextStartedActivityForResult.intent, Activity.RESULT_CANCELED, null)
            assertTrue(activity.isFinishing)
            assertNull(shadowOf(app).nextStartedService)
            assertEquals(!justSwitchedOn, app.home.settings.value.subtitles.enabled)
            assertEquals(justSwitchedOn, Listening.status.value.wasRefused)
        }
        assertFalse("naming sounds needs the same permission", app.home.settings.value.learning.nameSounds)
    }

    @Test
    fun `the microphone permission comes first, and without it there is no second question`() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val activity = ask(justSwitchedOn = true).get()
        val asked = shadowOf(activity).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), asked.requestedPermissions.toList())
        activity.onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED))
        assertTrue(activity.isFinishing)
        assertFalse(app.home.settings.value.subtitles.enabled)
    }

    private fun allowSound() = shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)

    private fun ask(justSwitchedOn: Boolean): ActivityController<AskActivity> {
        app.home.change { it.copy(subtitles = it.subtitles.copy(enabled = true), learning = it.learning.copy(nameSounds = true)) }
        val intent = Intent(app as Context, AskActivity::class.java).putExtra(AskActivity.JUST_SWITCHED_ON, justSwitchedOn)
        return Robolectric.buildActivity(AskActivity::class.java, intent).create()
    }
}
