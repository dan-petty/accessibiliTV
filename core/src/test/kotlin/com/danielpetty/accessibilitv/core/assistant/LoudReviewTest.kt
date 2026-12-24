package com.danielpetty.accessibilitv.core.assistant

import com.danielpetty.accessibilitv.core.guard.LoudLog
import com.danielpetty.accessibilitv.core.guard.LoudMoment
import com.danielpetty.accessibilitv.core.settings.AdAction
import com.danielpetty.accessibilitv.core.settings.AdHandling
import com.danielpetty.accessibilitv.core.settings.Adjustment
import com.danielpetty.accessibilitv.core.settings.AppRule
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.isWeakenedBy
import com.danielpetty.accessibilitv.core.settings.adjusted
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoudReviewTest {
    private val start = Instant.parse("2026-12-24T20:14:00Z").toEpochMilli()
    private val hour = 3_600_000L
    private val labels = mapOf("com.tube" to "YouTube", "com.films" to "Films")

    private fun moment(minutes: Int, app: String? = "com.tube", isAd: Boolean = false, turnedDown: Boolean = false) =
        LoudMoment(start + minutes * 60_000L, app, isAd, loudDb = 17.0, leftDb = 4.0, durationMs = 900, turnedDown = turnedDown)

    private class Answers(val answer: String?) : AssistantModel {
        lateinit var question: JsonObject
        lateinit var schema: JsonObject

        override fun startConversation(instructions: String, tools: List<ToolSpec>) = error("not used here")
        override suspend fun answerAsJson(instructions: String, question: String, schema: JsonObject): JsonObject? {
            this.question = Json.parseToJsonElement(question).jsonObject
            this.schema = schema
            return answer?.let { Json.parseToJsonElement(it).jsonObject }
        }
    }

    private suspend fun review(model: Answers, log: LoudLog, settings: Settings = Settings()) =
        LoudReview(model, { labels[it] ?: it }, ZoneOffset.UTC).of(log, settings, nowMs = start + hour)

    @Test
    fun `it looks again when somebody has turned the TV down twice, or after many loud moments`() {
        val reactions = listOf(moment(0, turnedDown = true), moment(1), moment(2, turnedDown = true))
        val now = start + hour
        assertTrue(LoudLog(reactions).needsReview(now))
        assertFalse(LoudLog(reactions.take(2)).needsReview(now), "once can be by chance")
        assertTrue(LoudLog(List(15) { moment(it) }).needsReview(now))
        assertFalse(LoudLog(List(14) { moment(it) }).needsReview(now))
        assertFalse(LoudLog(List(30) { moment(it, app = null) }).needsReview(now), "nobody can say what to change")
        assertFalse(LoudLog(List(30) { moment(it, turnedDown = true).copy(leftDb = 17.0) }).needsReview(now), "the protection was switched off")
    }

    @Test
    fun `it rests for hours and looks only at what is new`() {
        val moments = List(20) { moment(it, turnedDown = true) }
        assertFalse(LoudLog(moments, reviewedAt = start - 1).needsReview(start + 2 * hour))
        assertTrue(LoudLog(moments, reviewedAt = start - 1).needsReview(start + 3 * hour))
        assertFalse(LoudLog(moments, reviewedAt = moments.last().at).needsReview(start + 9 * hour))
    }

    @Test
    fun `the assistant sees what happened, what holds it down now, and what it did before`() = runTest {
        val model = Answers("""{"changes":[]}""")
        val settings = Settings(adjustments = listOf(Adjustment("com.tube", onlyAds = true, db = 2.0)))
        val log = LoudLog(listOf(moment(-600), moment(0, isAd = true, turnedDown = true), moment(3, "com.films")), reviewedAt = start - 1)
        assertEquals(emptyList(), review(model, log, settings))
        assertEquals(
            listOf(
                "Thu 20:14 YouTube, advertisement: 17 dB louder than speech, about 4 dB left, then somebody turned the TV down",
                "Thu 20:17 Films: 17 dB louder than speech, about 4 dB left",
            ),
            model.question["loud_moments"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        val tube = model.question["held_down_now"]!!.jsonArray.first().jsonObject
        assertEquals("YouTube", tube["app"]!!.jsonPrimitive.content)
        assertEquals("turned down by 10.0 dB", tube["advertisements"]!!.jsonPrimitive.content)
        assertEquals("2.0", tube["adjusted_by_you_so_far_db"]!!.jsonObject["advertisements"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a sound answer becomes an adjustment that can only make the TV quieter`() = runTest {
        val model = Answers("""{"changes":[{"app":"YouTube","only_advertisements":true,"db":3,"reason":"You turned the TV down\nafter two advertisements."}]}""")
        val changes = review(model, LoudLog(listOf(moment(0, isAd = true, turnedDown = true))))
        assertEquals(listOf(Adjustment("com.tube", true, 3.0, "You turned the TV down after two advertisements.", start + hour)), changes)
        assertFalse(Settings().isWeakenedBy(Settings().adjusted(changes)))
    }

    @Test
    fun `advertisements that the person wants left alone are left alone`() = runTest {
        val log = LoudLog(listOf(moment(0, isAd = true, turnedDown = true)))
        val leave = AdHandling(AdAction.LEAVE)
        val wanted = listOf(Settings(ads = leave), Settings(apps = mapOf("com.tube" to AppRule(adAction = AdAction.LEAVE))))
        for (settings in wanted) {
            val model = Answers("""{"changes":[{"app":"YouTube","only_advertisements":true,"db":3,"reason":"r"},{"app":"YouTube","only_advertisements":false,"db":2,"reason":"r"}]}""")
            assertEquals(listOf(false), review(model, log, settings).map { it.onlyAds })
            val now = model.question["held_down_now"]!!.jsonArray.single().jsonObject
            assertEquals("treated like everything else, as the person wants", now["advertisements"]!!.jsonPrimitive.content)
        }
        val here = Settings(ads = leave, apps = mapOf("com.tube" to AppRule(adAction = AdAction.SOFTEN)))
        assertEquals(1, review(Answers("""{"changes":[{"app":"YouTube","only_advertisements":true,"db":3,"reason":"r"}]}"""), log, here).size)
    }

    @Test
    fun `everything else in an answer is ignored`() = runTest {
        fun change(app: String = "\"Films\"", onlyAds: String = "false", db: String = "2") = """{"app":$app,"only_advertisements":$onlyAds,"db":$db,"reason":"r"}"""
        val wrong = listOf(
            change(app = "\"Nobody\""), change(app = "null"), change(db = "0"), change(db = "-3"), change(db = "5"), change(db = "\"2\""), change(db = "null"),
            change(onlyAds = "null"), change(onlyAds = "true"), "7", "{}",
        )
        val log = LoudLog(listOf(moment(0, "com.films")))
        for (item in wrong) assertEquals(emptyList(), review(Answers("""{"changes":[$item]}"""), log), item)
        assertEquals(1, review(Answers("""{"changes":[${change()}]}"""), log).size)
        assertEquals(3, review(Answers("""{"changes":[${List(9) { change() }.joinToString()}]}"""), log).size, "no more than three at once")
        for (answer in listOf(null, "{}", """{"changes":null}""", """{"changes":{}}""")) assertEquals(emptyList(), review(Answers(answer), log), "$answer")
    }

    @Test
    fun `only apps from the list can be named`() = runTest {
        val model = Answers("""{"changes":[]}""")
        review(model, LoudLog(listOf(moment(0), moment(1, "com.films"))))
        val item = model.schema["properties"]!!.jsonObject["changes"]!!.jsonObject["items"]!!.jsonObject
        assertEquals(listOf("YouTube", "Films"), item["properties"]!!.jsonObject["app"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(item["properties"]!!.jsonObject.keys.toList(), item["required"]!!.jsonArray.map { it.jsonPrimitive.content })
    }
}
