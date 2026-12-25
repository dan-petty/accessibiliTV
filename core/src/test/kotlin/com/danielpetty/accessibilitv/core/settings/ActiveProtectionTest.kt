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
        val advert = settings.protectionIn(Situation(player, 30, isAd = true))
        assertEquals(13.0 to 5.0, advert.softenDb to advert.softenVoicesDb, "only the advert is turned down for being one")
        val programme = settings.protectionIn(Situation(player, 30, isAd = false))
        assertEquals(5.0 to 5.0, programme.softenDb to programme.softenVoicesDb)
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
    fun `what the assistant adjusts comes on top, for one app only`() {
        val settings = Settings(ads = AdHandling(AdAction.SOFTEN, 8.0), adjustments = listOf(Adjustment(player, onlyAds = true, db = 3.0), Adjustment(player, onlyAds = false, db = 2.0)))
        val advert = settings.protectionIn(Situation(player, isAd = true))
        assertEquals(11.0 to 2.0, advert.softenDb to advert.extraCareDb)
        val programme = settings.protectionIn(Situation(player))
        assertEquals(0.0 to 2.0, programme.softenDb to programme.extraCareDb)
        assertEquals(Settings().protectionIn(Situation("com.other", isAd = true)), settings.protectionIn(Situation("com.other", isAd = true)))
        val leftAlone = settings.copy(ads = AdHandling(AdAction.LEAVE))
        assertEquals(0.0, leftAlone.protectionIn(Situation(player, isAd = true)).softenDb, "whoever wants adverts left alone gets that")
    }

    @Test
    fun `adjustments add up to a limit, and only taking one back can make anything louder`() {
        val further = listOf(Adjustment(player, onlyAds = true, db = 3.0, reason = "a", at = 1))
        val once = Settings().adjusted(further)
        assertEquals(further, once.adjustments)
        val thrice = once.adjusted(further).adjusted(listOf(Adjustment(player, onlyAds = true, db = 3.0, reason = "b", at = 2)))
        assertEquals(listOf(Adjustment(player, onlyAds = true, db = Adjustment.MAX_DB, reason = "b", at = 2)), thrice.adjustments)
        assertEquals(thrice, thrice.adjusted(further), "there is no more to be had")
        assertTrue(thrice.isWeakenedBy(once))
        assertTrue(once.isWeakenedBy(Settings()))

        val random = Random(4)
        repeat(2_000) {
            val before = random.settings()
            val more = List(random.nextInt(4)) { Adjustment(listOf(player, "com.other").random(random), random.nextBoolean(), random.nextDouble(-2.0, 12.0)) }
            assertFalse(before.isWeakenedBy(before.adjusted(more)), "$more on top of $before")
        }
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
    fun `quiet speech is lifted while subtitles are on, and only by those who asked for it`() {
        val asked = Settings(protection = Protection(liftQuietSpeechDb = 5.0))
        val on = Subtitles(enabled = true)
        assertEquals(0.0, asked.protectionIn(Situation()).liftDb)
        assertEquals(5.0, asked.copy(subtitles = on).protectionIn(Situation()).liftDb)
        assertEquals(0.0, Settings(subtitles = on).protectionIn(Situation()).liftDb, "nothing gets louder unless somebody asks for it")
        assertTrue(asked.isWeakenedBy(asked.copy(subtitles = on)))
        assertFalse(Settings().isWeakenedBy(Settings(subtitles = on)))
    }

    @Test
    fun `what would only count later is flagged as well`() {
        val off = Settings(protection = Protection(enabled = false, strength = Strength.STRONG))
        assertTrue(off.isWeakenedBy(Settings(protection = Protection(enabled = false, strength = Strength.GENTLE))))
        assertTrue(off.isWeakenedBy(Settings(protection = Protection(enabled = true, strength = Strength.STANDARD))))
        assertFalse(off.isWeakenedBy(Settings(protection = Protection(enabled = true, strength = Strength.STRONG))))
        assertTrue(Settings().isWeakenedBy(Settings(protection = Protection(liftQuietSpeechDb = 1.0))), "subtitles are off, but may be switched on")
    }

    @Test
    fun `an app rule that undercuts the general setting is flagged for that app only`() {
        val now = Settings()
        val weaker = now.weakerIn(now.copy(apps = mapOf(player to AppRule(strength = Strength.GENTLE))))
        assertTrue(weaker.isNotEmpty())
        assertTrue(weaker.all { it.app == player })
    }

    @Test
    fun `a rule for an app that is like the general one makes no difference`() {
        val settings = Settings()
        fun with(rule: AppRule) = settings.copy(apps = mapOf(player to rule))
        for (rule in listOf(AppRule(), AppRule(adAction = settings.ads.action, adSoftenDb = settings.ads.softenDb), AppRule(settings.protection.strength, softenDb = 0.0))) {
            assertTrue(settings.meansTheSameAs(with(rule)) && with(rule).meansTheSameAs(settings), "$rule")
        }
        for (rule in listOf(AppRule(adAction = AdAction.MUTE), AppRule(adSoftenDb = settings.ads.softenDb + 1), AppRule(Strength.STRONG), AppRule(softenDb = 1.0))) {
            assertFalse(settings.meansTheSameAs(with(rule)), "$rule")
        }
        assertFalse(settings.meansTheSameAs(settings.copy(subtitles = settings.subtitles.copy(textScale = 1.5))))
    }

    @Test
    fun `only the parts of a new rule are kept that make a difference`() {
        val before = Settings(apps = mapOf("films" to AppRule(softenDb = 3.0)))
        fun kept(rule: AppRule, app: String = player) = before.copy(apps = before.apps + (app to rule)).withoutIdleRules(before).apps[app]
        val general = AppRule(before.protection.strength, adAction = before.ads.action, adSoftenDb = before.ads.softenDb)
        assertEquals(null, kept(general))
        assertEquals(AppRule(softenDb = 3.0), kept(general.copy(softenDb = 3.0), app = "films"), "what was there before stays")
        assertEquals(AppRule(Strength.STRONG), kept(general.copy(strength = Strength.STRONG)))
        assertEquals(AppRule(adSoftenDb = 20.0), kept(general.copy(adSoftenDb = 20.0)))
        val mutedElsewhere = before.copy(ads = before.ads.copy(action = AdAction.MUTE), apps = mapOf(player to general))
        assertEquals(AppRule(adAction = before.ads.action), mutedElsewhere.withoutIdleRules(before).apps[player], "this one is an exception")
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
            val slow = listOf(player, "com.other", "com.third", null).any { app ->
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
            adjustments = listOf(Adjustment(player, true, 99.0), Adjustment(player, true, 1.0), Adjustment("", true, 1.0), Adjustment("com.other", false, -1.0)),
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
        assertEquals(listOf(Adjustment(player, true, Adjustment.MAX_DB)), wild.adjustments)
        assertEquals("en-US", wild.subtitles.speechLanguage)
        assertEquals(null, wild.subtitles.translateTo)
        assertEquals(Hub(host = "192.168.1.20", speechPort = 1, analysisPort = 65_535), wild.hub)
        assertEquals(wild, wild.sane(), "cleaning twice changes nothing")
    }

    @Test
    fun `an address may have been copied from anywhere`() {
        for (text in listOf("192.168.1.20", "http://192.168.1.20:8080/v1", "192.168.1.20:8081", " https://192.168.1.20/ ")) assertEquals("192.168.1.20", Hub(text).sane().host)
        assertEquals("tower.local", Hub("tower.local").sane().host)
        assertEquals("fd00::1:2", Hub("fd00::1:2").sane().host)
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
        subtitles = Subtitles(enabled = nextBoolean()),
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
        adjustments = listOf(player, "com.other", "com.third").filter { nextInt(3) == 0 }.map { Adjustment(it, onlyAds = nextBoolean(), db = nextInt(1, 9).toDouble()) },
    )
}
