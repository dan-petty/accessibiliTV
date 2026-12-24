package com.danielpetty.accessibilitv.core.settings

import kotlinx.serialization.json.Json
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ActiveProtectionTest {
    private val player = "com.example.player"

    @Test
    fun `quiet hours may cross midnight`() {
        val night = QuietHours(enabled = true, startMinute = 21 * 60, endMinute = 7 * 60)
        assertTrue(night.covers(23 * 60))
        assertTrue(night.covers(0))
        assertTrue(night.covers(21 * 60))
        assertFalse(night.covers(7 * 60))
        assertFalse(night.covers(12 * 60))
        assertFalse(night.copy(enabled = false).covers(23 * 60))
        assertTrue(night.copy(endMinute = 21 * 60).covers(12 * 60), "equal start and end is the whole day")
    }

    @Test
    fun `an app rule, quiet hours and an advert add up`() {
        val settings = Settings(
            ads = AdHandling(AdAction.SOFTEN, 8.0),
            quietHours = QuietHours(enabled = true, startMinute = 0, endMinute = 60, softenDb = 3.0),
            apps = mapOf(player to AppRule(softenDb = 2.0)),
        )
        assertEquals(13.0, settings.protectionIn(Situation(player, 30, isAd = true)).softenDb)
        assertEquals(5.0, settings.protectionIn(Situation(player, 30, isAd = false)).softenDb)
        assertEquals(0.0, settings.protectionIn(Situation("com.other", 90, isAd = false)).softenDb)
    }

    @Test
    fun `an app can have its own way with adverts`() {
        val settings = Settings(apps = mapOf(player to AppRule(adAction = AdAction.MUTE)))
        assertTrue(settings.protectionIn(Situation(player, isAd = true)).mute)
        assertFalse(settings.protectionIn(Situation(player, isAd = false)).mute)
        assertFalse(settings.protectionIn(Situation("com.other", isAd = true)).mute)
    }

    @Test
    fun `a quieter change is not flagged and a louder one is`() {
        val now = Settings()
        assertFalse(now.isWeakenedBy(now))
        assertFalse(now.isWeakenedBy(now.copy(ads = AdHandling(AdAction.MUTE))))
        assertFalse(now.isWeakenedBy(now.copy(protection = now.protection.copy(strength = Strength.STRONG))))
        assertTrue(now.isWeakenedBy(now.copy(ads = now.ads.copy(softenDb = 7.0))))
        assertTrue(now.isWeakenedBy(now.copy(protection = now.protection.copy(enabled = false))))
        assertTrue(now.isWeakenedBy(now.copy(protection = now.protection.copy(liftQuietSpeechDb = 6.0))))
        assertTrue(now.isWeakenedBy(now.copy(learning = Learning(enabled = false))))
    }

    @Test
    fun `an app rule that undercuts the general setting is flagged for that app only`() {
        val now = Settings()
        val weaker = now.weakerIn(now.copy(apps = mapOf(player to AppRule(strength = Strength.GENTLE))))
        assertTrue(weaker.isNotEmpty())
        assertTrue(weaker.all { it.app == player })
    }

    @Test
    fun `moving quiet hours is flagged even when they get longer`() {
        val now = Settings(quietHours = QuietHours(enabled = true, startMinute = 21 * 60, endMinute = 7 * 60))
        val moved = now.copy(quietHours = now.quietHours.copy(startMinute = 22 * 60, endMinute = 12 * 60))
        assertEquals(setOf(21 * 60), now.weakerIn(moved).map { it.minuteOfDay }.toSet())
    }

    /** The shortcut of looking once per stretch of the day must agree with looking at every minute. */
    @Test
    fun `checking the edges of quiet hours finds the same as checking every minute`() {
        val random = Random(20261224)
        repeat(400) {
            val before = random.settings()
            val after = random.settings()
            val slow = (before.apps.keys + after.apps.keys + null).any { app ->
                (0 until MINUTES_PER_DAY).any { minute ->
                    listOf(true, false).any { ad ->
                        val s = Situation(app, minute, ad)
                        !after.protectionIn(s).protectsAtLeastAsMuchAs(before.protectionIn(s))
                    }
                }
            }
            assertEquals(slow, before.weakerIn(after).isNotEmpty(), "before=$before\nafter=$after")
        }
    }

    @Test
    fun `values from outside are brought into range`() {
        val wild = Settings(
            protection = Protection(extraCareDb = -40.0, liftQuietSpeechDb = 90.0),
            ads = AdHandling(softenDb = Double.NaN),
            quietHours = QuietHours(startMinute = -60, endMinute = 5000, softenDb = 400.0),
            apps = mapOf("" to AppRule(), player to AppRule(softenDb = -5.0, adSoftenDb = Double.POSITIVE_INFINITY)),
            subtitles = Subtitles(speechLanguage = " ", translateTo = "", textScale = 0.0, backgroundOpacity = 7.0),
            hub = Hub(host = " 192.168.1.20 ", speechPort = 0, analysisPort = 70_000),
        ).sane()
        assertEquals(0.0, wild.protection.extraCareDb)
        assertEquals(Protection.MAX_LIFT_DB, wild.protection.liftQuietSpeechDb)
        assertEquals(0.0, wild.ads.softenDb)
        assertEquals(23 * 60, wild.quietHours.startMinute)
        assertEquals(5000 - 3 * MINUTES_PER_DAY, wild.quietHours.endMinute)
        assertEquals(MAX_REDUCTION_DB, wild.quietHours.softenDb)
        assertEquals(setOf(player), wild.apps.keys)
        assertEquals(AppRule(softenDb = 0.0, adSoftenDb = MAX_REDUCTION_DB), wild.apps[player])
        assertEquals("en-US", wild.subtitles.speechLanguage)
        assertEquals(null, wild.subtitles.translateTo)
        assertEquals(Hub(host = "192.168.1.20", speechPort = 1, analysisPort = 65_535), wild.hub)
        assertEquals(wild, wild.sane(), "cleaning twice changes nothing")
    }

    @Test
    fun `another provider starts with its own models`() {
        val claude = Assistant(AssistantProvider.CLAUDE, model = "claude-opus-5-6", captionModel = "claude-haiku-5-5")
        assertEquals(claude, claude.from(AssistantProvider.CLAUDE))
        assertEquals(Assistant(AssistantProvider.HOME_SERVER), claude.from(AssistantProvider.HOME_SERVER))
    }

    @Test
    fun `settings survive being saved, and files from other versions still load`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val settings = Random(7).settings()
        assertEquals(settings, json.decodeFromString(Settings.serializer(), json.encodeToString(Settings.serializer(), settings)))
        assertEquals(Settings(), json.decodeFromString(Settings.serializer(), """{"someFutureField":{"a":1}}"""))
    }

    private fun Random.settings() = Settings(
        protection = Protection(nextInt(8) > 0, Strength.entries.random(this), nextInt(4).toDouble(), nextInt(4).toDouble()),
        ads = AdHandling(AdAction.entries.random(this), nextInt(4).toDouble()),
        quietHours = QuietHours(nextBoolean(), nextInt(MINUTES_PER_DAY), nextInt(MINUTES_PER_DAY), nextInt(3).toDouble()),
        apps = listOf(player, "com.other").filter { nextBoolean() }.associateWith {
            AppRule(
                strength = if (nextBoolean()) null else Strength.entries.random(this),
                softenDb = nextInt(3).toDouble(),
                adAction = if (nextBoolean()) null else AdAction.entries.random(this),
                adSoftenDb = if (nextBoolean()) null else nextInt(4).toDouble(),
            )
        },
    )
}
