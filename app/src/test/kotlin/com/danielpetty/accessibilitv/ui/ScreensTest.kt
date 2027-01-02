package com.danielpetty.accessibilitv.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import com.danielpetty.accessibilitv.core.ads.AdPattern
import com.danielpetty.accessibilitv.core.assistant.KnownApp
import com.danielpetty.accessibilitv.core.guard.Coverage
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.Learned
import com.danielpetty.accessibilitv.core.guard.LoudMoment
import com.danielpetty.accessibilitv.core.settings.AdAction
import com.danielpetty.accessibilitv.core.settings.AdHandling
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreensTest : RemoteControl() {
    private val working = GuardStatus(
        coverage = Coverage.PROTECTED,
        playing = true,
        app = "tv.example.films",
        output = "HDMI ARC",
        loudnessDb = 7.0,
        gainDb = -5.0,
        learned = Learned(sounds = 12, expected = 20, came = 18, trusted = 12),
    )

    @Test
    fun `the arrow keys lead through the list and into a page, and Back leads out again`() {
        show { MainScreen(rule.activity.home) }
        focused().assertTextContains("Protection", substring = true)
        picture("not-switched-on")

        focus("Apps")
        focus("Set-up")
        rule.onNodeWithText("1. Switch the protection on").assertExists()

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
    fun `the page says how well the guard knows what comes again, and nothing of it once that is switched off`() {
        var settings by mutableStateOf(Settings())
        show { ProtectionPage(working, switchedOn = true, app = "Films", settings = settings) { settings = it(settings) } }
        focus("Be ready for sounds that come again")
        focused().assertTextContains("It knows 12 so far", substring = true)
        picture("protection-learned")
        press(Key.DirectionCenter)
        assertFalse(settings.learning.enabled)
        focused().assertTextContains("Be ready for sounds that come again")
        assertFalse(isThere(hasText("It knows", substring = true)))
    }

    @Test
    fun `the page names the apps that a choice for every app does not reach`() {
        val apps = listOf("Films", "Clips", "Songs").map { KnownApp(it, it) }
        val settings = Settings(apps = mapOf("Films" to AppRule(Strength.GENTLE), "Clips" to AppRule(adAction = AdAction.MUTE), "Songs" to AppRule(softenDb = 3.0)))
        show { ProtectionPage(working, switchedOn = true, app = "Films", settings = settings, apps = apps) {} }
        rule.onNodeWithText("something else is set for Films.", substring = true).assertExists()
        press(Key.DirectionDown, times = 6)
        rule.onNodeWithText("something else is set for Clips.", substring = true).assertExists()
        picture("protection-exceptions")
    }

    @Test
    fun `every state of the protection fits its card`() {
        var status by mutableStateOf<GuardStatus?>(null)
        var on by mutableStateOf(true)
        var isSaved by mutableStateOf(true)
        show { ProtectionPage(status, on, "A film service with a rather long name", Settings(), isSaved = isSaved) {} }
        picture("state-starting")
        for (coverage in Coverage.entries) {
            val pastIt = coverage == Coverage.BYPASSED || coverage == Coverage.NOT_WORKING
            rule.runOnUiThread { status = working.copy(coverage = coverage, volumeLowered = pastIt) }
            picture("state-${coverage.name.lowercase()}")
        }
        rule.runOnUiThread { status = working.copy(coverage = Coverage.BYPASSED, isInput = true, volumeLowered = true, isLoweringDoubtful = true) }
        picture("state-input")
        rule.runOnUiThread {
            status = working
            isSaved = false
        }
        picture("state-not-saved")
        rule.runOnUiThread { on = false }
        picture("state-off")
    }

    @Test
    fun `whoever comes from a film without protection is told so, although all is well by now`() {
        var status by mutableStateOf(working)
        val trouble = "Films sends its sound past the protection. Loud sounds in this app are not held down."
        show { ProtectionPage(status, switchedOn = true, app = "Films", Settings(), trouble) {} }
        assertFalse("this one goes through it", isThere(hasText(trouble)))
        rule.runOnUiThread { status = working.copy(playing = false) }
        rule.waitForIdle()
        assertTrue(isThere(hasText(trouble)))
        picture("state-went-past")
    }

    @Test
    fun `apps show where their sound goes`() {
        val films = KnownApp("Films", "tv.example.films")
        val apps = listOf(KnownApp("Clips", "tv.example.clips"), films, KnownApp("News", "tv.example.news"))
        val findings = GuardMemory(
            soundChecks = mapOf("tv.example.clips@HDMI ARC" to true),
            paths = mapOf("tv.example.films@HDMI ARC" to false),
            adPatterns = mapOf("tv.example.clips" to AdPattern(confirmed = true)),
        )
        val settings = Settings(apps = mapOf(films.packageName to AppRule(softenDb = 6.0)))
        var opened: KnownApp? = null
        show { AppsPage(apps, settings, findings, "HDMI ARC", asksAndroid = true) { opened = it } }
        rule.onNodeWithText("Goes past the protection").assertExists()
        rule.onNodeWithText("Not checked yet").assertExists()
        focus("Films")
        picture("apps")
        press(Key.DirectionCenter)
        assertEquals(films, opened)
    }

    @Test
    fun `an app that also shows channels of the TV may hand over only some of its sound`() {
        val apps = listOf(KnownApp("Live TV", "tv.example.live"))
        val findings = GuardMemory(soundChecks = mapOf("tv.example.live@HDMI ARC" to true, "tv.example.live@input@HDMI ARC" to false))
        show { AppsPage(apps, Settings(), findings, "HDMI ARC", asksAndroid = true) {} }
        rule.onNodeWithText("Some of it goes past the protection").assertExists()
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
            AppPage(KnownApp("Films", "tv.example.films"), chosen, AdHandling(), GuardMemory(), "HDMI ARC", canCheck = true, onRule = { chosen = it }, onCheck = {}, onAdBreaks = {}, onForget = { forgotten = true })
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

        focus("Turn this app down by: less")
        press(Key.DirectionDown)
        focused().assertTextContains("As everywhere", substring = true)
        press(Key.DirectionRight, times = 2)
        press(Key.DirectionCenter)
        assertEquals(AppRule(adAction = AdAction.SOFTEN), chosen)
        focus("Turn its advertisements down by: less")
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals("it begins with what counts everywhere", AppRule(adAction = AdAction.SOFTEN, adSoftenDb = 10.0), chosen)
        picture("app-adverts")
        press(Key.DirectionUp)
        focused().assertTextContains("Turn down", substring = true)
        press(Key.DirectionLeft, times = 2)
        press(Key.DirectionCenter)
        assertEquals("no part of the rule stays behind", null, chosen)

        press(Key.DirectionDown, times = 8)
        focused().assertTextContains("Start over with this app", substring = true)
        press(Key.DirectionCenter)
        assertTrue(forgotten)
        picture("app-end")
    }

    @Test
    fun `an app that gives no sign of its advertisements has no settings for them`() {
        show {
            AppPage(KnownApp("Netflix", "com.netflix.ninja"), null, AdHandling(), GuardMemory(), "HDMI ARC", canCheck = true, onRule = {}, onCheck = {}, onAdBreaks = {}, onForget = {})
        }
        focus("Start over with this app")
        rule.onNodeWithText("This app gives no sign of its advertisements", substring = true).assertExists()
        rule.onNodeWithText("When an advertisement plays here").assertDoesNotExist()
        picture("app-without-sign")
    }

    @Test
    fun `subtitles are switched on, allowed and set with the remote control`() {
        var settings by mutableStateOf(Settings())
        var status by mutableStateOf(CaptionStatus())
        var asked = 0
        var surroundOff by mutableStateOf(false)
        show {
            SubtitlesPage(status, guardRuns = true, hasAssistant = false, surroundOff, settings, onAsk = { asked++ }, onSurround = { surroundOff = true }) { settings = it(settings) }
        }
        focus("Show what is said")
        picture("subtitles-off")
        press(Key.DirectionCenter)
        assertTrue(settings.subtitles.enabled)
        press(Key.DirectionDown)
        focused().assertTextContains("Give the permission", substring = true)
        picture("subtitles-permission")
        press(Key.DirectionCenter)
        assertEquals(1, asked)
        rule.runOnUiThread { status = CaptionStatus(isRunning = true, speech = SpeechState.LISTENING) }
        rule.waitForIdle()
        rule.onNodeWithText("Give the permission").assertDoesNotExist()

        // The rows that are done go away, and the focus stays on the page.
        focused().assertTextContains("Show what is said", substring = true)
        press(Key.DirectionDown)
        focused().assertTextContains("Turn surround sound off", substring = true)
        picture("subtitles-surround")
        press(Key.DirectionCenter)
        assertTrue(surroundOff)
        rule.onNodeWithText("Turn surround sound off").assertDoesNotExist()
        focused().assertTextContains("Show what is said", substring = true)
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
        show { SubtitlesPage(status, guardRuns = true, hasAssistant = false, surroundOff = true, settings, onAsk = {}, onSurround = {}) {} }
        val running = CaptionStatus(isRunning = true, speech = SpeechState.LISTENING)
        for ((name, state) in listOf(
            "blocked" to running.copy(blocked = "A film service with a rather long name"),
            "instead" to running.copy(homeTrouble = SpeechState.KEY_REFUSED),
            "too-slow" to running.copy(speech = SpeechState.NOT_USABLE),
        )) {
            rule.runOnUiThread { status = state }
            picture("subtitles-$name")
        }
    }

    @Test
    fun `the steps say what is done`() {
        show { SetupSteps(SetupState(guard = true, loudness = true, messages = true), {}, {}, {}, {}, {}) }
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
        focus("Licences")
        picture("about-end")
    }
}
