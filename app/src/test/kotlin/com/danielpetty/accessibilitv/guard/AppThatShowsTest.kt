package com.danielpetty.accessibilitv.guard

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.PatternMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppThatShowsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val packages = shadowOf(context.packageManager)

    /** Says that [app] can show what has an address that begins with [path]. Without one, the app only names the type, as some do. */
    private fun canShow(app: String, path: String?) {
        val screen = ComponentName(app, "$app.Screen")
        packages.addActivityIfNotPresent(screen)
        val filter = IntentFilter(Intent.ACTION_VIEW).apply {
            addDataType("vnd.android.cursor.item/channel")
            if (path == null) return@apply
            addDataScheme("content")
            addDataAuthority("android.media.tv", null)
            addDataPath(path, PatternMatcher.PATTERN_PREFIX)
        }
        packages.addIntentFilterForActivity(screen, filter)
    }

    @Test
    fun `an app that has a number for itself is the one`() {
        packages.setPackagesForUid(10052, "livetv")
        assertEquals("livetv", context.appThatShows(10052))
    }

    @Test
    fun `of all the parts of a TV that share a number, it is the one that can show a channel or an HDMI input`() {
        // Others can do that as well, but they have another number.
        canShow("iptv", null)
        for ((i, path) in listOf(null, "/channel", "/passthrough").withIndex()) {
            val number = 1000 + i
            packages.setPackagesForUid(number, "android", "settings$i", "livetv$i", "inputs$i")
            assertNull(context.appThatShows(number))
            canShow("livetv$i", path)
            assertEquals("livetv$i", context.appThatShows(number))
        }
    }

    @Test
    fun `nobody is named when it can be one of two, or when Android does not know the number`() {
        packages.setPackagesForUid(1000, "android", "channels", "inputs")
        canShow("channels", "/channel")
        canShow("inputs", "/passthrough")
        assertNull(context.appThatShows(1000))
        assertNull(context.appThatShows(4711))
    }
}
