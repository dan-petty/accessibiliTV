package com.danielpetty.accessibilitv.core.assistant

import com.danielpetty.accessibilitv.core.settings.AdAction
import com.danielpetty.accessibilitv.core.settings.AdHandling
import com.danielpetty.accessibilitv.core.settings.AppRule
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Protection
import com.danielpetty.accessibilitv.core.settings.QuietHours
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Strength
import com.danielpetty.accessibilitv.core.settings.Subtitles
import com.danielpetty.accessibilitv.core.settings.isWeakenedBy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SettingsToolsTest {
    private val youtube = KnownApp("YouTube", "com.google.android.youtube.tv")
    private val prime = KnownApp("Prime Video", "com.amazon.amazonvideo.livingroom")
    private val tools = SettingsTools(listOf(youtube, prime, KnownApp("YouTube TV", "com.google.android.youtube.tvunplugged")))

    private fun call(name: String, input: String) = ToolCall("1", name, Json.parseToJsonElement(input).jsonObject)
    private fun applied(name: String, input: String, from: Settings = Settings()): Settings =
        assertIs<ToolOutcome.Apply>(tools.decide(call(name, input), from)).change.applyTo(from)

    /** What the TV says about a call. */
    private fun said(call: ToolCall, settings: Settings): String = when (val outcome = tools.decide(call, settings)) {
        is ToolOutcome.Apply -> outcome.change.inWords(settings)
        is ToolOutcome.AskFirst -> outcome.change.inWords(settings)
        is ToolOutcome.Reject -> outcome.reason
    }

    @Test
    fun `louder adverts in one app can be turned down further at once`() {
        val after = applied("set_ad_handling", """{"app":"youtube","action":"soften","soften_db":14}""")
        assertEquals(AppRule(adAction = AdAction.SOFTEN, adSoftenDb = 14.0), after.apps[youtube.packageName])
        assertEquals(Settings().ads, after.ads, "other apps keep the general setting")
    }

    @Test
    fun `nobody promises anything about advertisements that cannot be recognised`() {
        val netflix = KnownApp("Netflix", "com.netflix.ninja")
        val call = call("set_ad_handling", """{"app":"netflix","action":"mute"}""")
        assertTrue("gives no sign" in assertIs<ToolOutcome.Reject>(SettingsTools(listOf(youtube, netflix)).decide(call, Settings())).reason)
    }

    @Test
    fun `letting more sound through needs agreement`() {
        val louder = listOf(
            call("set_ad_handling", """{"app":null,"action":"leave","soften_db":null}"""),
            call("set_ad_handling", """{"app":"Prime Video","action":null,"soften_db":2}"""),
            call("set_protection", """{"strength":"gentle","extra_care_db":null,"lift_quiet_speech_db":null}"""),
            call("set_protection", """{"strength":null,"extra_care_db":null,"lift_quiet_speech_db":8}"""),
            call("set_app_care", """{"app":"YouTube","strength":"gentle","soften_db":null}"""),
        )
        for (call in louder) {
            assertIs<ToolOutcome.AskFirst>(tools.decide(call, Settings()), call.toString())
            assertIs<ToolOutcome.AskFirst>(tools.decide(call, Settings(protection = Protection(enabled = false))), "it would count once the protection is on again: $call")
        }
    }

    @Test
    fun `the protection can be switched on in this way but not off`() {
        val off = Settings(protection = Protection(enabled = false))
        assertTrue(applied("set_protection", """{"switch_on":true}""", from = off).protection.enabled)
        assertIs<ToolOutcome.Reject>(tools.decide(call("set_protection", """{"switch_on":false}"""), Settings()))
        assertIs<ToolOutcome.Reject>(tools.decide(call("set_protection", """{"switch_on":true}"""), Settings()))
    }

    @Test
    fun `quiet speech is only raised while subtitles are on, and nobody is left in the dark about that`() {
        val lift = assertIs<ToolOutcome.AskFirst>(tools.decide(call("set_protection", """{"lift_quiet_speech_db":6}"""), Settings())).change
        assertEquals("Quiet speech: raised by up to 6 dB while subtitles are on. They are off now", lift.inWords(Settings()))
        assertEquals("Quiet speech: raised by up to 6 dB while subtitles are on", lift.inWords(Settings(subtitles = Subtitles(enabled = true))), "the same wish may switch them on")

        val subtitles = assertIs<ToolOutcome.Apply>(tools.decide(call("set_subtitles", """{"enabled":true}"""), Settings())).change
        assertEquals("Subtitles: on", subtitles.inWords(Settings()))
        val lifting = Settings(protection = Protection(liftQuietSpeechDb = 4.0))
        assertEquals("Subtitles: on. Quiet speech is raised by up to 4 dB while they are on", subtitles.inWords(lifting))
        assertIs<ToolOutcome.AskFirst>(tools.decide(call("set_subtitles", """{"enabled":true}"""), lifting))
    }

    @Test
    fun `apps that keep a setting of their own are named`() {
        fun said(name: String, input: String, vararg rules: Pair<KnownApp, AppRule>): String {
            val settings = Settings(apps = rules.associate { (app, rule) -> app.packageName to rule } + ("gone.from.this.tv" to AppRule(Strength.GENTLE, adAction = AdAction.LEAVE)))
            return said(call(name, input), settings)
        }
        val mute = """{"app":null,"action":"mute"}"""
        val lower = """{"app":null,"soften_db":14}"""
        assertEquals("Advertisements in every app: muted", said("set_ad_handling", mute, youtube to AppRule(adSoftenDb = 12.0)), "it follows, whatever the number says")
        assertEquals("Advertisements in every app: muted, except in YouTube", said("set_ad_handling", mute, youtube to AppRule(adAction = AdAction.SOFTEN)))
        assertEquals("Advertisements in every app: turned down by 14 dB, except in YouTube", said("set_ad_handling", lower, youtube to AppRule(adSoftenDb = 12.0), prime to AppRule(adAction = AdAction.SOFTEN)))
        assertEquals("Protection: strong, except in YouTube and Prime Video", said("set_protection", """{"strength":"strong"}""", youtube to AppRule(Strength.GENTLE), prime to AppRule(Strength.STANDARD)))
        assertEquals("Protection: strong", said("set_protection", """{"strength":"strong"}""", youtube to AppRule(Strength.STRONG), prime to AppRule(softenDb = 3.0)))
    }

    @Test
    fun `a number that does nothing now does not come as a surprise later`() {
        val muted = applied("set_ad_handling", """{"app":null,"action":"mute","soften_db":0}""")
        assertEquals(AdHandling(AdAction.MUTE, 8.0), muted.ads)
        val oneApp = applied("set_ad_handling", """{"app":"YouTube","action":"mute","soften_db":0}""")
        assertEquals(AppRule(adAction = AdAction.MUTE), oneApp.apps[youtube.packageName])
        // Whoever only names a number wants it to count.
        val left = Settings(ads = AdHandling(AdAction.LEAVE))
        assertEquals(AdHandling(AdAction.SOFTEN, 12.0), applied("set_ad_handling", """{"app":null,"soften_db":12}""", from = left).ads)
    }

    @Test
    fun `a change is described by what it does`() {
        val outcome = tools.decide(call("set_quiet_hours", """{"enabled":true,"start":"21:30","end":"7:00","soften_db":6}"""), Settings())
        val change = assertIs<ToolOutcome.Apply>(outcome).change
        assertEquals("Quiet hours: 21:30 to 07:00, everything turned down by 6 dB", change.inWords(Settings()))
        assertEquals(QuietHours(true, 21 * 60 + 30, 7 * 60, 6.0), change.applyTo(Settings()).quietHours)
        assertEquals("Every value was null, so there was nothing to change.", said(call("set_app_care", """{"app":"YouTube","strength":null}"""), Settings()))
        assertEquals("Every value was null, so there was nothing to change.", said(call("set_ad_handling", """{"app":null}"""), Settings()))
    }

    @Test
    fun `a change can say how things are, whoever has changed them since`() {
        fun asSet(name: String, input: String, settings: Settings): List<String> = when (val outcome = tools.decide(call(name, input), Settings())) {
            is ToolOutcome.Apply -> outcome.change.asSetIn(settings)
            is ToolOutcome.AskFirst -> outcome.change.asSetIn(settings)
            is ToolOutcome.Reject -> error(outcome.reason)
        }
        val since = Settings(
            protection = Protection(enabled = false, strength = Strength.GENTLE, extraCareDb = 1.0, liftQuietSpeechDb = 2.0),
            ads = AdHandling(AdAction.MUTE),
            quietHours = QuietHours(enabled = false),
            apps = mapOf(youtube.packageName to AppRule(softenDb = 5.0)),
            subtitles = Subtitles(textScale = 1.25, atTop = false, pace = CaptionPace.LIVE, translateTo = "de", describeSounds = true, polish = false),
        )
        assertEquals(
            listOf("Protection: gentle", "Loudness limit: 1 dB below the usual one", "Quiet speech: raised by up to 2 dB while subtitles are on. They are off now"),
            asSet("set_protection", """{"strength":"strong","extra_care_db":6,"lift_quiet_speech_db":8}""", since),
        )
        assertEquals(listOf("Advertisements in every app: muted"), asSet("set_ad_handling", """{"soften_db":14}""", since))
        assertEquals(listOf("Advertisements in YouTube: muted"), asSet("set_ad_handling", """{"app":"YouTube","soften_db":14}""", since))
        assertEquals(listOf("Protection in YouTube: gentle", "YouTube: turned down by 5 dB"), asSet("set_app_care", """{"app":"YouTube","strength":"strong","soften_db":9}""", since))
        assertEquals(listOf("Quiet hours: off"), asSet("set_quiet_hours", """{"enabled":true}""", since))
        assertEquals(
            listOf("Subtitles: off", "Subtitle size: 125%", "Subtitles at the bottom", "Subtitles appear word by word", "Subtitles translated to de", "Sounds are described in words", "Misheard words are left alone"),
            asSet("set_subtitles", """{"enabled":true,"size_percent":150,"position":"top","pace":"calm","translate_to":"es","describe_sounds":false,"fix_mistakes":true}""", since),
        )
    }

    @Test
    fun `subtitle wishes never need agreement`() {
        val after = applied(
            "set_subtitles",
            """{"enabled":true,"size_percent":150,"position":"top","pace":"calm","translate_to":"es","describe_sounds":false,"fix_mistakes":null}""",
        ).subtitles
        assertTrue(after.enabled && after.atTop && !after.describeSounds && after.polish)
        assertEquals(1.5, after.textScale)
        assertEquals(CaptionPace.CALM, after.pace)
        assertEquals("es", after.translateTo)
        val back = applied("set_subtitles", """{"translate_to":"off"}""", from = Settings(subtitles = after))
        assertEquals(null, back.subtitles.translateTo)
    }

    @Test
    fun `an exact app name wins over a longer one that contains it, and unknown names are refused`() {
        assertEquals(setOf(youtube.packageName), applied("set_app_care", """{"app":"You Tube","strength":"strong","soften_db":3}""").apps.keys)
        val unknown = assertIs<ToolOutcome.Reject>(tools.decide(call("set_app_care", """{"app":"Netflix","strength":"strong","soften_db":3}"""), Settings()))
        assertTrue("Prime Video" in unknown.reason)
    }

    @Test
    fun `values out of range, of the wrong type or missing are refused and not clamped`() {
        val bad = listOf(
            "set_ad_handling" to """{"app":null,"action":"soften","soften_db":99}""",
            "set_ad_handling" to """{"app":null,"action":"soften","soften_db":-3}""",
            "set_ad_handling" to """{"app":null,"action":"soften","soften_db":"12"}""",
            "set_ad_handling" to """{"app":null,"action":"explode","soften_db":3}""",
            "set_ad_handling" to """{}""",
            "set_quiet_hours" to """{"enabled":"yes","start":null,"end":null,"soften_db":3}""",
            "set_quiet_hours" to """{"enabled":true,"start":"25:00","end":null,"soften_db":3}""",
            "set_protection" to """{"strength":["strong"],"extra_care_db":3,"lift_quiet_speech_db":null}""",
            "set_subtitles" to """{"translate_to":"es; rm -rf"}""",
            "set_subtitles" to """{"enabled":"yes","pace":"calm"}""",
            "set_subtitles" to """{"size_percent":"150%","pace":"calm"}""",
            "set_protection" to """{"switch_on":"yes","strength":"strong"}""",
            "delete_everything" to """{}""",
        )
        for ((name, input) in bad) assertIs<ToolOutcome.Reject>(tools.decide(call(name, input), Settings()), "$name $input")
    }

    @Test
    fun `asking for what is already set is reported as no change`() {
        assertIs<ToolOutcome.Reject>(tools.decide(call("set_ad_handling", """{"app":null,"action":"soften","soften_db":8}"""), Settings()))
    }

    /** Whatever the model sends, a change that is made without asking never lets more sound through. */
    @Test
    fun `no call can weaken protection without agreement`() {
        val random = Random(99)
        var made = 0
        repeat(20_000) {
            val spec = tools.specs.random(random)
            val properties = spec.inputSchema.getValue("properties").jsonObject
            val input = JsonObject(properties.mapValues { (name, schema) -> random.valueFor(name, schema.jsonObject) })
            val before = random.settings()
            when (val outcome = tools.decide(ToolCall("x", spec.name, input), before)) {
                is ToolOutcome.Apply -> {
                    made++
                    assertFalse(before.isWeakenedBy(outcome.change.applyTo(before)), "$spec $input from $before")
                }
                is ToolOutcome.AskFirst -> assertTrue(before.isWeakenedBy(outcome.change.applyTo(before)))
                is ToolOutcome.Reject -> Unit
            }
        }
        assertTrue(made > 2_000, "the test only means something if many calls got through: $made")
    }

    @Test
    fun `schemas keep to what strict tool use accepts`() {
        val allowed = setOf("type", "properties", "required", "additionalProperties", "description", "enum", "anyOf")
        fun check(schema: JsonObject, where: String) {
            assertTrue(allowed.containsAll(schema.keys), "$where uses ${schema.keys - allowed}")
            schema["anyOf"]?.jsonArray?.forEach { check(it.jsonObject, where) }
            schema["properties"]?.jsonObject?.let { properties ->
                assertEquals(properties.keys, schema.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet(), where)
                assertFalse(schema.getValue("additionalProperties").jsonPrimitive.boolean, where)
                properties.forEach { (name, property) -> check(property.jsonObject, "$where.$name") }
            }
        }
        for (spec in tools.specs) check(spec.inputSchema, spec.name)
    }

    private fun Random.valueFor(name: String, schema: JsonObject): JsonElement {
        if (nextInt(12) == 0) return listOf(JsonPrimitive("nonsense"), JsonPrimitive(-7), JsonPrimitive(1e9), JsonArray(emptyList()), JsonObject(emptyMap())).random(this)
        if (nextInt(3) == 0) return JsonNull
        val options = (schema["enum"] ?: (schema["anyOf"] as? JsonArray)?.first()?.jsonObject?.get("enum"))?.jsonArray
        return when {
            options != null -> options.random(this)
            name == "app" -> JsonPrimitive(listOf("YouTube", "Prime Video", "Unheard Of").random(this))
            name == "start" || name == "end" -> JsonPrimitive("%02d:%02d".format(nextInt(24), nextInt(60)))
            name == "translate_to" -> JsonPrimitive(listOf("es", "off", "fr-CA").random(this))
            name == "size_percent" -> JsonPrimitive(nextInt(60, 220))
            "boolean" in schema.getValue("type").toString() -> JsonPrimitive(nextBoolean())
            else -> JsonPrimitive(nextInt(0, 14))
        }
    }

    private fun Random.settings() = Settings(
        protection = Settings().protection.copy(enabled = nextInt(4) > 0, strength = Strength.entries.random(this), extraCareDb = nextInt(6).toDouble(), liftQuietSpeechDb = nextInt(9).toDouble()),
        ads = AdHandling(AdAction.entries.random(this), nextInt(14).toDouble()),
        quietHours = QuietHours(nextBoolean(), nextInt(1440), nextInt(1440), nextInt(8).toDouble()),
        subtitles = Subtitles(enabled = nextBoolean()),
        apps = if (nextBoolean()) emptyMap() else mapOf(youtube.packageName to AppRule(Strength.entries.random(this), nextInt(8).toDouble(), null, nextInt(14).toDouble())),
    )
}
