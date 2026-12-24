package com.danielpetty.accessibilitv.ui

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.danielpetty.accessibilitv.core.ads.AdPattern
import com.danielpetty.accessibilitv.core.assistant.KnownApp
import com.danielpetty.accessibilitv.core.guard.Coverage
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.LoudMoment
import com.danielpetty.accessibilitv.core.settings.AppRule
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Strength
import com.danielpetty.accessibilitv.core.settings.Subtitles
import com.danielpetty.accessibilitv.core.subtitle.CaptionStatus
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import com.danielpetty.accessibilitv.home.Guard
import com.danielpetty.accessibilitv.home.SetupState
import com.danielpetty.accessibilitv.home.home
import com.danielpetty.accessibilitv.savePicture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Goes through the screens with the keys of a remote control, and leaves a picture of each in build/pictures. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xlarge-long-notround-television-xhdpi-keyshidden-dpad")
class ScreensTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>(ComposeUiTestConfig(inputMode = InputMode.Keyboard))

    private lateinit var view: View
    private val working = GuardStatus(coverage = Coverage.PROTECTED, playing = true, app = "tv.example.films", output = "HDMI ARC", loudnessDb = 7.0, gainDb = -5.0)

    @Test
    fun `the arrow keys lead through the list and into a page, and Back leads out again`() {
        show { MainScreen(rule.activity.home) }
        focused().assertTextContains("Protection", substring = true)
        picture("not-switched-on")

        focus("Apps")
        focus("Set-up")
        rule.onNodeWithText("4. Turn surround sound off").assertExists()

        press(Key.DirectionRight)
        focused().assertTextContains("1. Switch the protection on", substring = true)
        press(Key.DirectionDown, times = 3)
        back()
        focused().assertTextContains("Set-up", substring = true)

        // The page is entered where it was left, and it is left for its own place and not for the nearest one.
        press(Key.DirectionRight)
        focused().assertTextContains("4. Turn surround sound off", substring = true)
        press(Key.DirectionLeft)
        focused().assertTextContains("Set-up", substring = true)
        rule.onNodeWithText("4. Turn surround sound off").assertExists()
    }

    @Test
    fun `the whole screen while everything works`() {
        rule.runOnUiThread { Guard.heard(working) }
        show { MainScreen(rule.activity.home) }
        press(Key.DirectionRight)
        picture("main")
    }

    @Test
    fun `loud sounds, adverts and quiet hours can be set with the remote control`() {
        var settings by mutableStateOf(Settings())
        show { ProtectionPage(working, switchedOn = true, app = "Films", settings = settings) { settings = it(settings) } }
        focus("Hold loud sounds down")
        picture("protection")
        press(Key.DirectionCenter)
        assertFalse(settings.protection.enabled)
        press(Key.DirectionCenter)
        assertTrue(settings.protection.enabled)

        press(Key.DirectionDown)
        focused().assertTextContains("Standard", substring = true)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals(Strength.STRONG, settings.protection.strength)

        press(Key.DirectionDown)
        focus("Extra care: less")
        // There is nothing below zero, and the button stays where it is.
        press(Key.DirectionCenter)
        assertEquals(0.0, settings.protection.extraCareDb, 0.0)
        rule.onNode(hasContentDescription("Extra care: less")).assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionCenter, times = 2)
        assertEquals(2.0, settings.protection.extraCareDb, 0.0)
        picture("protection-strong")

        press(Key.DirectionDown, times = 12)
        picture("protection-end")
    }

    @Test
    fun `every state of the protection fits its card`() {
        var status by mutableStateOf<GuardStatus?>(null)
        var on by mutableStateOf(true)
        show { ProtectionPage(status, on, "A film service with a rather long name", Settings()) {} }
        picture("state-starting")
        for (coverage in Coverage.entries) {
            val pastIt = coverage == Coverage.BYPASSED || coverage == Coverage.NOT_WORKING
            rule.runOnUiThread { status = working.copy(coverage = coverage, volumeLowered = pastIt) }
            picture("state-${coverage.name.lowercase()}")
        }
        rule.runOnUiThread { on = false }
        picture("state-off")
    }

    @Test
    fun `apps show what the sound check found`() {
        val films = KnownApp("Films", "tv.example.films")
        val apps = listOf(KnownApp("Clips", "tv.example.clips"), films, KnownApp("News", "tv.example.news"))
        val findings = GuardMemory(
            soundChecks = mapOf("tv.example.clips@HDMI ARC" to true, "tv.example.films@HDMI ARC" to false),
            adPatterns = mapOf("tv.example.clips" to AdPattern(confirmed = true)),
        )
        val settings = Settings(apps = mapOf(films.packageName to AppRule(softenDb = 6.0)))
        var opened: KnownApp? = null
        show { AppsPage(apps, settings, findings, "HDMI ARC") { opened = it } }
        rule.onNodeWithText("Goes past the protection").assertExists()
        rule.onNodeWithText("Not checked yet").assertExists()
        focus("Films")
        picture("apps")
        press(Key.DirectionCenter)
        assertEquals(films, opened)
    }

    @Test
    fun `a loud moment leads to its app and back to the same row`() {
        val home = rule.activity.home
        home.forgetLoud()
        listOf("tv.example.films", "tv.example.clips", "tv.example.news").forEachIndexed { i, app ->
            home.noteLoud(LoudMoment(1_800_000_000_000 + i * 60_000, app, isAd = i == 1, loudDb = 14.0 + i, leftDb = 1.0 + 2 * i, durationMs = 900, what = if (i == 1) "siren" else null))
        }
        show { MainScreen(home) }
        focus("Loud moments")
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        focused().assertTextContains("15 dB louder than speech, about 3 dB left, siren", substring = true)
        picture("loud")
        press(Key.DirectionCenter)
        focused().assertTextContains("Check the sound", substring = true)
        back()
        focused().assertTextContains("siren", substring = true)

        // Walking away from the app leads to another place, and later not back into the middle of this one.
        press(Key.DirectionCenter)
        press(Key.DirectionLeft)
        press(Key.DirectionDown)
        focused().assertTextContains("Apps", substring = true)
        press(Key.DirectionUp)
        focused().assertTextContains("Loud moments", substring = true)
        press(Key.DirectionRight)
        focused().assertTextContains("16 dB louder", substring = true)
        back()
        focused().assertTextContains("Loud moments", substring = true)
    }

    @Test
    fun `an app gets rules of its own, and loses them again`() {
        var chosen by mutableStateOf<AppRule?>(null)
        var forgotten = false
        show {
            AppPage(KnownApp("Films", "tv.example.films"), chosen, GuardMemory(), "HDMI ARC", canCheck = true, onRule = { chosen = it }, onCheck = {}, onAdBreaks = {}, onForget = { forgotten = true })
        }
        focused().assertTextContains("Check the sound", substring = true)
        picture("app")
        press(Key.DirectionDown)
        focused().assertTextContains("As everywhere", substring = true)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals(AppRule(strength = Strength.GENTLE), chosen)
        press(Key.DirectionLeft)
        press(Key.DirectionCenter)
        assertEquals(null, chosen)
        press(Key.DirectionDown, times = 8)
        focused().assertTextContains("Start over with this app", substring = true)
        press(Key.DirectionCenter)
        assertTrue(forgotten)
        picture("app-end")
    }

    @Test
    fun `subtitles are switched on, allowed and set with the remote control`() {
        var settings by mutableStateOf(Settings())
        var status by mutableStateOf(CaptionStatus())
        var asked = 0
        show { SubtitlesPage(status, guardRuns = true, hasAssistant = false, settings, app = { "Films" }, onAsk = { asked++ }) { settings = it(settings) } }
        focus("Show what is said")
        picture("subtitles-off")
        press(Key.DirectionCenter)
        assertTrue(settings.subtitles.enabled)
        press(Key.DirectionDown)
        focused().assertTextContains("Give the permission", substring = true)
        picture("subtitles-permission")
        press(Key.DirectionCenter)
        assertEquals(1, asked)
        press(Key.DirectionUp)
        rule.runOnUiThread { status = CaptionStatus(isRunning = true, speech = SpeechState.LISTENING) }
        rule.waitForIdle()
        rule.onNodeWithText("Give the permission").assertDoesNotExist()
        picture("subtitles-on")

        focus("At once")
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals(CaptionPace.CALM, settings.subtitles.pace)
        rule.onNodeWithText("Repair misheard words").assertExists()

        focus("Spoken language: previous")
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals("et-EE", settings.subtitles.speechLanguage)
        press(Key.DirectionLeft)
        press(Key.DirectionCenter)
        assertEquals("en-US", settings.subtitles.speechLanguage)

        focus("Translate into: previous")
        press(Key.DirectionCenter)
        assertEquals("the last one comes before the first", "vi-VN", settings.subtitles.translateTo)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals(null, settings.subtitles.translateTo)

        focus("Size: less")
        press(Key.DirectionRight)
        press(Key.DirectionCenter, times = 9)
        assertEquals(2.0, settings.subtitles.textScale, 0.0)
        picture("subtitles-look")
        focus("At the bottom")
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertTrue(settings.subtitles.atTop)
        picture("subtitles-end")
    }

    @Test
    fun `every state of the subtitles fits its card`() {
        val settings = Settings(subtitles = Subtitles(enabled = true, translateTo = "de-DE"))
        var status by mutableStateOf(CaptionStatus())
        show { SubtitlesPage(status, guardRuns = true, hasAssistant = false, settings, app = { "A film service with a rather long name" }, onAsk = {}) {} }
        val running = CaptionStatus(isRunning = true, speech = SpeechState.LISTENING)
        for ((name, state) in listOf(
            "blocked" to running.copy(blockedApp = "tv.example.films"),
            "instead" to running.copy(homeTrouble = SpeechState.KEY_REFUSED),
            "too-slow" to running.copy(speech = SpeechState.NOT_USABLE),
        )) {
            rule.runOnUiThread { status = state }
            picture("subtitles-$name")
        }
    }

    @Test
    fun `the steps say what is done`() {
        show { SetupSteps(SetupState(guard = true, loudness = true), {}, {}, {}, {}, {}) }
        focus("3. Let it recognise advertisements")
        picture("setup")
    }

    @Test
    fun `the licences can be read, and Back leads to where they were opened`() {
        show { MainScreen(rule.activity.home) }
        focus("What to expect")
        press(Key.DirectionRight)
        focus("Licences")
        press(Key.DirectionCenter)
        focused().assertTextContains("accessibiliTV contains work of others", substring = true)
        press(Key.DirectionDown, times = 2)
        picture("licences")
        back()
        focused().assertTextContains("Licences", substring = true)
    }

    @Test
    fun `everything that can go wrong can be read to the end`() {
        show { AboutPage("1.0", onNotices = {}) }
        press(Key.Tab)
        picture("about")
        press(Key.DirectionDown, times = 7)
        picture("about-end")
    }

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        view = LocalView.current
        AppTheme(content)
    }

    private fun focused() = rule.onNode(isFocused())

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun press(key: Key, times: Int = 1) = repeat(times) {
        rule.onRoot().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    /** Walks down until the row or button with this text or description has the focus. */
    private fun focus(name: String) {
        repeat(20) {
            if (rule.onAllNodes(isFocused() and (hasText(name, substring = true) or hasContentDescription(name))).fetchSemanticsNodes().isNotEmpty()) return
            press(if (rule.onAllNodes(isFocused()).fetchSemanticsNodes().isEmpty()) Key.Tab else Key.DirectionDown)
        }
        rule.onNode(hasText(name, substring = true) or hasContentDescription(name)).assertIsFocused()
    }

    private fun picture(name: String) {
        rule.waitForIdle()
        rule.runOnUiThread { view.rootView.let { savePicture(name, it.width, it.height, it::draw) } }
    }
}
